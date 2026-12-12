// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

/// @title SlhDsaSha2128s
/// @notice SLH-DSA-SHA2-128s signature verification after FIPS 205 (security category 1: a
///         32-byte public key `PK.seed ‖ PK.root`, a 7,856-byte signature, SHA-256 only).
///
///         Written for this repository from the standard. It is **not audited**. It is tested
///         against NIST ACVP and BouncyCastle vectors (`test/crypto/`); verification costs about
///         0.8M gas, plus roughly 126k gas of calldata for the signature.
///
/// @dev Parameters (FIPS 205 table 2): n = 16, h = 63, d = 7, h' = 9, a = 12, k = 14, lg_w = 4,
///      m = 30, len = 35. Comments name the algorithm of the standard each function implements.
///
///      Every tree and chain step is one call of the SHA-256 precompile over
///      `PK.seed ‖ toByte(0, 48) ‖ ADRSc ‖ M`, built in place in a memory buffer. `ADRSc` is the
///      22-byte compressed address: layer(1) ‖ tree(8) ‖ type(1) ‖ word1(4) ‖ word2(4) ‖ word3(4),
///      held left-aligned in one stack word and written with a single `mstore`, which also clears
///      the first ten bytes of the message behind it — so the address is always written before the
///      message.
///
///      The result of every precompile call is checked. A call that failed would leave its input
///      standing where the hash is expected, which for a WOTS+ chain is a value the sender chose.
library SlhDsaSha2128s {
    uint256 internal constant PUBLIC_KEY_BYTES = 32;
    uint256 internal constant SIGNATURE_BYTES = 7856;

    // Signature layout: R(16) ‖ SIG_FORS(14 × 13 × 16) ‖ SIG_HT(7 × (35 + 9) × 16).
    uint256 private constant FORS_OFFSET = 16;
    uint256 private constant HT_OFFSET = 2928;
    uint256 private constant XMSS_BYTES = 704;

    error Sha256Failed();

    /// @notice Verifies a "pure" SLH-DSA signature with an empty context string over `message`
    ///         (Algorithm 24), the form `ML-DSA`/`SLH-DSA` services (PKCS#11 3.2, cloud KMS,
    ///         BouncyCastle) produce by default.
    function verify(bytes32 publicKey, bytes32 message, bytes calldata signature) internal view returns (bool) {
        // M' = toByte(0, 1) ‖ toByte(|ctx| = 0, 1) ‖ M
        return verifyInternal(publicKey, abi.encodePacked(bytes2(0), message), signature);
    }

    /// @notice `slh_verify_internal` (Algorithm 20) over an already formatted message `M'`.
    function verifyInternal(bytes32 publicKey, bytes memory mPrime, bytes calldata signature)
        internal
        view
        returns (bool)
    {
        if (signature.length != SIGNATURE_BYTES) return false;

        uint256 h; // buffer of the two-node hashes (F, H)
        uint256 t; // buffer of the long hashes (T_len, T_k)
        {
            bytes memory hBuffer = new bytes(160);
            bytes memory tBuffer = new bytes(704);
            assembly ("memory-safe") {
                h := add(hBuffer, 32)
                t := add(tBuffer, 32)
                // PK.seed, followed by 48 zero bytes (the buffers are freshly allocated).
                mstore(h, and(publicKey, 0xffffffffffffffffffffffffffffffff00000000000000000000000000000000))
                mstore(t, and(publicKey, 0xffffffffffffffffffffffffffffffff00000000000000000000000000000000))
            }
        }

        // H_msg for category 1 = MGF1-SHA-256(R ‖ PK.seed ‖ SHA-256(R ‖ PK.seed ‖ PK.root ‖ M'), 30).
        uint256 digest;
        {
            bytes16 r = bytes16(signature[:16]);
            bytes16 seed = bytes16(publicKey);
            bytes32 inner = sha256(abi.encodePacked(r, seed, bytes16(publicKey << 128), mPrime));
            digest = uint256(sha256(abi.encodePacked(r, seed, inner, uint32(0))));
        }
        // md: bytes 0..21 (k × a = 168 bits); idx_tree: the low 54 bits of bytes 21..28;
        // idx_leaf: the low 9 bits of bytes 28..30.
        uint256 tree = (digest >> 32) & ((1 << 54) - 1);
        uint256 leaf = (digest >> 16) & 0x1ff;

        uint256 sig;
        assembly ("memory-safe") {
            sig := signature.offset
        }

        (uint256 node, uint256 ok) =
            _forsPublicKey(h, t, sig + FORS_OFFSET, digest >> 88, (tree << 184) | (leaf << 144));
        uint256 htOk;
        (node, htOk) = _hypertreeRoot(h, t, sig + HT_OFFSET, node, tree, leaf);
        if (ok & htOk != 1) revert Sha256Failed();

        return bytes16(bytes32(node)) == bytes16(publicKey << 128);
    }

    /// @dev `ht_verify` (Algorithm 13) without the final comparison: from the FORS public key up
    ///      d = 7 layers of XMSS trees.
    function _hypertreeRoot(uint256 h, uint256 t, uint256 sig, uint256 node, uint256 tree, uint256 leaf)
        private
        view
        returns (uint256 root, uint256 ok)
    {
        ok = 1;
        root = node;
        for (uint256 layer = 0; layer < 7; ++layer) {
            uint256 adrs = (layer << 248) | (tree << 184);
            uint256 xmss = sig + layer * XMSS_BYTES;
            uint256 wotsOk;
            uint256 climbOk;
            (root, wotsOk) = _wotsPublicKey(h, t, xmss, root, adrs | (leaf << 144));
            // type TREE = 2
            (root, climbOk) = _climb(h, xmss + 560, root, adrs | (2 << 176), leaf, 9);
            ok &= wotsOk & climbOk;
            leaf = tree & 0x1ff;
            tree >>= 9;
        }
    }

    /// @dev `fors_pkFromSig` (Algorithm 17). `base` is the address with the tree address and the key
    ///      pair address set; `md` holds the 14 indices of 12 bits each, first index on top.
    function _forsPublicKey(uint256 h, uint256 t, uint256 sig, uint256 md, uint256 base)
        private
        view
        returns (uint256 publicKey, uint256 ok)
    {
        assembly ("memory-safe") {
            // ADRS of T_k first (type FORS_ROOTS = 4): the roots are written behind it below.
            mstore(add(t, 64), or(base, shl(176, 4)))
        }
        base |= 3 << 176; // type FORS_TREE
        ok = 1;
        for (uint256 i = 0; i < 14; ++i) {
            uint256 position = (i << 12) | ((md >> (156 - 12 * i)) & 0xfff); // tree index at height 0
            uint256 secret = sig + 208 * i; // secret value, then 12 authentication nodes
            uint256 node;
            uint256 leafOk;
            assembly ("memory-safe") {
                mstore(add(h, 64), or(base, shl(80, position)))
                calldatacopy(add(h, 86), secret, 16)
                leafOk := staticcall(gas(), 2, h, 102, 0x00, 32)
                node := mload(0x00)
            }
            uint256 climbOk;
            (node, climbOk) = _climb(h, secret + 16, node, base, position, 12);
            ok &= leafOk & climbOk;
            assembly ("memory-safe") {
                mstore(add(t, add(86, mul(16, i))), node)
            }
        }
        uint256 rootsOk;
        assembly ("memory-safe") {
            rootsOk := staticcall(gas(), 2, t, 310, 0x00, 32)
            publicKey := mload(0x00)
        }
        ok &= rootsOk;
    }

    /// @dev Walks an authentication path of `height` nodes up from `node`, which sits at `position`
    ///      (the tree index at height 0): the path part of `fors_pkFromSig` and of `xmss_pkFromSig`
    ///      (Algorithms 17 and 11). `base` has every address field but height and index set.
    function _climb(uint256 h, uint256 auth, uint256 node, uint256 base, uint256 position, uint256 height)
        private
        view
        returns (uint256 root, uint256 ok)
    {
        assembly ("memory-safe") {
            ok := 1
            for { let j := 0 } lt(j, height) { j := add(j, 1) } {
                mstore(add(h, 64), or(base, or(shl(112, add(j, 1)), shl(80, shr(add(j, 1), position)))))
                switch and(shr(j, position), 1)
                case 0 {
                    mstore(add(h, 86), node)
                    calldatacopy(add(h, 102), add(auth, mul(16, j)), 16)
                }
                default {
                    calldatacopy(add(h, 86), add(auth, mul(16, j)), 16)
                    mstore(add(h, 102), node)
                }
                ok := and(ok, staticcall(gas(), 2, h, 118, 0x00, 32))
                node := mload(0x00)
            }
            root := node
        }
    }

    /// @dev `wots_pkFromSig` (Algorithm 8). `base` is the address with layer, tree and key pair set
    ///      (type WOTS_HASH = 0); `message` is the 16-byte value in the upper half of the word.
    function _wotsPublicKey(uint256 h, uint256 t, uint256 sig, uint256 message, uint256 base)
        private
        view
        returns (uint256 publicKey, uint256 ok)
    {
        assembly ("memory-safe") {
            ok := 1
            // ADRS of T_len first (type WOTS_PK = 1): the chain ends are written behind it below.
            mstore(add(t, 64), or(base, shl(176, 1)))

            // 32 message digits of 4 bits, then the 3 digits of the checksum.
            let digits := shr(128, message)
            let checksum := 0
            for { let i := 0 } lt(i, 32) { i := add(i, 1) } {
                checksum := add(checksum, sub(15, and(shr(mul(4, i), digits), 0xf)))
            }
            digits := or(shl(12, digits), checksum)

            for { let i := 0 } lt(i, 35) { i := add(i, 1) } {
                mstore(add(h, 64), or(base, shl(112, i))) // chain address
                calldatacopy(add(h, 86), add(sig, mul(16, i)), 16)
                // chain (Algorithm 5): from the digit up to w - 1 = 15; the hash address is one byte.
                for { let j := and(shr(sub(136, mul(4, i)), digits), 0xf) } lt(j, 15) { j := add(j, 1) } {
                    mstore8(add(h, 85), j)
                    ok := and(ok, staticcall(gas(), 2, h, 102, add(h, 86), 32))
                }
                mstore(add(t, add(86, mul(16, i))), mload(add(h, 86)))
            }
            ok := and(ok, staticcall(gas(), 2, t, 646, 0x00, 32))
            publicKey := mload(0x00)
        }
    }
}
