// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import {IERC7913SignatureVerifier} from "@openzeppelin/contracts/interfaces/IERC7913.sol";
import {SlhDsaSha2128s} from "./SlhDsaSha2128s.sol";

/// @title SlhDsaSha2128sVerifier
/// @notice ERC-7913 verifier for SLH-DSA-SHA2-128s (FIPS 205). A signer is encoded as
///         `address(this) ‖ PK.seed ‖ PK.root` (52 bytes); it signs the 32-byte hash in "pure" mode
///         with an empty context string.
///
/// @dev Stateless: one instance per chain serves every account, paymaster policy and token.
///
///      This ERC-7913 address is also the seam for a later precompile (the Ethereum drafts
///      EIP-8051/8052 cover ML-DSA and Falcon, none covers SLH-DSA yet): a precompile-backed
///      verifier is a new contract, and a signer moves to it by replacing its 52 bytes
///      (`RegistryAccount.rotateSigners`, `EwpgPaymaster.setPolicySigner`). No token or registry
///      contract has to be redeployed.
contract SlhDsaSha2128sVerifier is IERC7913SignatureVerifier {
    function verify(bytes calldata key, bytes32 hash, bytes calldata signature) external view returns (bytes4) {
        if (key.length != SlhDsaSha2128s.PUBLIC_KEY_BYTES || !SlhDsaSha2128s.verify(bytes32(key), hash, signature)) {
            return 0xffffffff;
        }
        return IERC7913SignatureVerifier.verify.selector;
    }
}
