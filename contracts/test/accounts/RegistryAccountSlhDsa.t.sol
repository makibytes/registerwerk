// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Test.sol";
import {IERC7913SignatureVerifier} from "@openzeppelin/contracts/interfaces/IERC7913.sol";
import {Execution} from "@openzeppelin/contracts/interfaces/draft-IERC7579.sol";
import {IERC1271} from "@openzeppelin/contracts/interfaces/IERC1271.sol";
import {EntryPoint} from "@account-abstraction/contracts/core/EntryPoint.sol";
import {IEntryPoint} from "@account-abstraction/contracts/interfaces/IEntryPoint.sol";
import {PackedUserOperation} from "@account-abstraction/contracts/interfaces/PackedUserOperation.sol";
import {RegistryAccount} from "../../src/accounts/RegistryAccount.sol";
import {RegistryClaimIssuer} from "../../src/ecosystem/RegistryClaimIssuer.sol";
import {IIdentity} from "../../src/ecosystem/interfaces/IIdentity.sol";

/// @notice The hybrid account with a real SLH-DSA-SHA2-128s second signer, signed by BouncyCastle —
///         the implementation the backend uses in software, and the parameter set a PKCS#11 3.2 token
///         or Cloud KMS signs with. Everything lives at fixed addresses so that the signed hashes are
///         stable; `test/vectors/slh-dsa-sha2-128s-bc.json` holds them with their signatures.
///
///         If a hash changes (the account's domain, the operation's fields), the test names the new
///         one. Put it into the vector file and re-sign:
///         `cd backend && ./mvnw test -Dtest=SlhDsaContractVectorTest -Dregisterwerk.vectors.write=true`
contract RegistryAccountSlhDsaTest is Test {
    string constant VECTORS = "test/vectors/slh-dsa-sha2-128s-bc.json";

    address constant ENTRY_POINT = 0x00000000000000000000000000000000000e4337;
    address constant VERIFIER = 0x0000000000000000000000000000000000005105;
    address payable constant ACCOUNT = payable(0x000000000000000000000000000000000000Acc0);
    address constant ISSUER = 0x000000000000000000000000000000000000C1a1;
    address constant IDENTITY = 0x0000000000000000000000000000000000001d01;
    uint256 constant ECDSA_PK = 0xEC;
    uint256 constant TOPIC_KYC = 1;
    bytes4 constant INVALID = 0xffffffff;

    EntryPoint ep;
    RegistryAccount account;
    RegistryClaimIssuer issuer;
    bytes ecdsaSigner;
    bytes pqSigner;
    address bundler = address(0xB0D1E5);

    function setUp() public {
        deployCodeTo("EntryPoint.sol:EntryPoint", ENTRY_POINT);
        deployCodeTo("SlhDsaSha2128sVerifier.sol:SlhDsaSha2128sVerifier", VERIFIER);
        ep = EntryPoint(payable(ENTRY_POINT));
        ecdsaSigner = abi.encodePacked(vm.addr(ECDSA_PK));
        pqSigner = abi.encodePacked(VERIFIER, _bytes("message", "publicKey"));
        bytes[] memory signers = new bytes[](2);
        signers[0] = ecdsaSigner;
        signers[1] = pqSigner;
        deployCodeTo(
            "RegistryAccount.sol:RegistryAccount", abi.encode(ENTRY_POINT, signers, bytes(""), uint32(0)), ACCOUNT
        );
        deployCodeTo("RegistryClaimIssuer.sol:RegistryClaimIssuer", abi.encode(ACCOUNT), ISSUER);
        account = RegistryAccount(ACCOUNT);
        issuer = RegistryClaimIssuer(ISSUER);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    function _bytes(string memory vector, string memory field) internal view returns (bytes memory) {
        return vm.parseJsonBytes(vm.readFile(VECTORS), string.concat(".vectors.", vector, ".", field));
    }

    /// The post-quantum signature of `vector`, after checking that it was made over `hash`.
    function _pqSignature(string memory vector, bytes32 hash) internal view returns (bytes memory) {
        bytes32 signed = vm.parseJsonBytes32(vm.readFile(VECTORS), string.concat(".vectors.", vector, ".hash"));
        assertEq(hash, signed, string.concat("re-sign vector '", vector, "' over ", vm.toString(hash)));
        return _bytes(vector, "signature");
    }

    function _ecdsa(bytes32 hash) internal pure returns (bytes memory) {
        (uint8 v, bytes32 r, bytes32 s) = vm.sign(ECDSA_PK, hash);
        return abi.encodePacked(r, s, v);
    }

    function _multi(bytes memory ecdsaSignature, bytes memory pqSignature) internal view returns (bytes memory) {
        bytes[] memory signers = new bytes[](2);
        signers[0] = ecdsaSigner;
        signers[1] = pqSigner;
        bytes[] memory signatures = new bytes[](2);
        signatures[0] = ecdsaSignature;
        signatures[1] = pqSignature;
        return abi.encode(signers, signatures);
    }

    function _issueClaimOp() internal view returns (PackedUserOperation memory op) {
        Execution[] memory calls = new Execution[](1);
        calls[0] =
            Execution(ISSUER, 0, abi.encodeCall(RegistryClaimIssuer.registerClaim, (IDENTITY, TOPIC_KYC, hex"c1a1")));
        op.sender = ACCOUNT;
        op.callData = abi.encodeCall(account.execute, (bytes32(bytes1(0x01)), abi.encode(calls)));
        // verification gas 1.5M (the SLH-DSA check), call gas 500k
        op.accountGasLimits = bytes32((uint256(1_500_000) << 128) | 500_000);
    }

    function _handle(PackedUserOperation memory op) internal {
        PackedUserOperation[] memory ops = new PackedUserOperation[](1);
        ops[0] = op;
        vm.prank(bundler, bundler);
        ep.handleOps(ops, payable(bundler));
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    function test_verifier_acceptsBouncyCastleAndRejectsChanges() public {
        IERC7913SignatureVerifier verifier = IERC7913SignatureVerifier(VERIFIER);
        bytes memory key = _bytes("message", "publicKey");
        bytes32 hash = keccak256("registerwerk:slh-dsa:cross-implementation");
        bytes memory signature = _pqSignature("message", hash);

        uint256 before = gasleft();
        bytes4 result = verifier.verify(key, hash, signature);
        emit log_named_uint("SLH-DSA-SHA2-128s verification gas", before - gasleft());
        assertEq(result, IERC7913SignatureVerifier.verify.selector);

        assertEq(verifier.verify(key, keccak256("other"), signature), INVALID);
        assertEq(verifier.verify(abi.encodePacked(bytes32(key) ^ bytes32(uint256(1))), hash, signature), INVALID);
        assertEq(verifier.verify(hex"00", hash, signature), INVALID);
        assertEq(verifier.verify(key, hash, abi.encodePacked(signature, uint8(0))), INVALID);
        signature[4000] ^= 0x01;
        assertEq(verifier.verify(key, hash, signature), INVALID);
    }

    function test_userOp_hybridAccountIssuesAClaim() public {
        PackedUserOperation memory op = _issueClaimOp();
        bytes32 hash = ep.getUserOpHash(op);
        op.signature = _multi(_ecdsa(hash), _pqSignature("userOp", hash));

        uint256 before = gasleft();
        _handle(op);
        emit log_named_uint("handleOps gas for one hybrid operation", before - gasleft());

        assertTrue(issuer.isClaimValid(IIdentity(IDENTITY), TOPIC_KYC, "", hex"c1a1"));
    }

    /// A genuine post-quantum signature over something else does not stand in for this operation's.
    function test_userOp_withAStaleSlhDsaSignature_isRefused() public {
        PackedUserOperation memory op = _issueClaimOp();
        bytes32 hash = ep.getUserOpHash(op);
        op.signature = _multi(_ecdsa(hash), _bytes("message", "signature"));
        vm.expectRevert(abi.encodeWithSelector(IEntryPoint.FailedOp.selector, 0, "AA24 signature error"));
        _handle(op);
    }

    function test_isValidSignature_withSlhDsa() public view {
        bytes32 message = keccak256("bind this wallet");
        bytes32 digest = account.messageDigest(message);
        bytes memory signature = _multi(_ecdsa(digest), _pqSignature("erc1271", digest));
        assertEq(account.isValidSignature(message, signature), IERC1271.isValidSignature.selector);
    }

    function test_rotation_enrolsANewSlhDsaKey() public {
        bytes memory next = abi.encodePacked(VERIFIER, _bytes("enrolment", "publicKey"));
        bytes[] memory remove = new bytes[](1);
        remove[0] = pqSigner;
        bytes[] memory add = new bytes[](1);
        add[0] = next;
        bytes[] memory proofs = new bytes[](1);
        proofs[0] = _pqSignature("enrolment", account.enrolmentDigest(next));

        vm.prank(ACCOUNT);
        account.rotateSigners(remove, add, proofs);
        assertTrue(account.isSigner(next));
        assertFalse(account.isSigner(pqSigner));
    }
}
