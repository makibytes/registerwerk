// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Test.sol";
import {Account as OzAccount} from "@openzeppelin/contracts/account/Account.sol";
import {Execution} from "@openzeppelin/contracts/interfaces/draft-IERC7579.sol";
import {IEntryPoint as OzIEntryPoint} from "@openzeppelin/contracts/interfaces/IERC4337.sol";
import {IERC1271} from "@openzeppelin/contracts/interfaces/IERC1271.sol";
import {ERC721} from "@openzeppelin/contracts/token/ERC721/ERC721.sol";
import {MultiSignerERC7913} from "@openzeppelin/contracts/utils/cryptography/signers/MultiSignerERC7913.sol";
import {EntryPoint} from "@account-abstraction/contracts/core/EntryPoint.sol";
import {IEntryPoint} from "@account-abstraction/contracts/interfaces/IEntryPoint.sol";
import {PackedUserOperation} from "@account-abstraction/contracts/interfaces/PackedUserOperation.sol";
import {RegistryAccount} from "../../src/accounts/RegistryAccount.sol";
import {MockERC7913Verifier} from "../crypto/mocks/MockERC7913Verifier.sol";

contract CallTarget {
    address public lastCaller;
    uint256 public value;

    error Refused(uint256 v);

    function set(uint256 v) external {
        lastCaller = msg.sender;
        value = v;
    }

    function refuse(uint256 v) external pure {
        revert Refused(v);
    }
}

contract Collectible is ERC721("C", "C") {
    function mint(address to, uint256 id) external {
        _safeMint(to, id);
    }
}

/// @notice {RegistryAccount} against the real EntryPoint v0.9: hybrid N-of-N, rotation, ERC-1271.
///         The post-quantum leg is {MockERC7913Verifier} here, so that the tests can sign hashes they
///         compute; `RegistryAccountSlhDsa.t.sol` runs the same account with the SLH-DSA verifier.
contract RegistryAccountTest is Test {
    uint256 constant ECDSA_PK = 0xEC;
    bytes32 constant PQ_KEY = keccak256("pq-key");

    EntryPoint ep;
    MockERC7913Verifier verifier;
    RegistryAccount account;
    CallTarget target;

    bytes ecdsaSigner;
    bytes pqSigner;
    address bundler = address(0xB0D1E5);

    function setUp() public {
        ep = new EntryPoint();
        verifier = new MockERC7913Verifier();
        ecdsaSigner = abi.encodePacked(vm.addr(ECDSA_PK));
        pqSigner = abi.encodePacked(address(verifier), PQ_KEY);
        account = new RegistryAccount(OzIEntryPoint(address(ep)), _two(ecdsaSigner, pqSigner), "", 0);
        target = new CallTarget();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    function _two(bytes memory a, bytes memory b) internal pure returns (bytes[] memory list) {
        list = new bytes[](2);
        list[0] = a;
        list[1] = b;
    }

    function _one(bytes memory a) internal pure returns (bytes[] memory list) {
        list = new bytes[](1);
        list[0] = a;
    }

    function _ecdsa(uint256 pk, bytes32 hash) internal pure returns (bytes memory) {
        (uint8 v, bytes32 r, bytes32 s) = vm.sign(pk, hash);
        return abi.encodePacked(r, s, v);
    }

    function _mockPq(bytes32 key, bytes32 hash) internal pure returns (bytes memory) {
        return abi.encodePacked(keccak256(abi.encode(abi.encodePacked(key), hash)));
    }

    function _bothSign(bytes32 hash) internal view returns (bytes memory) {
        return abi.encode(_two(ecdsaSigner, pqSigner), _two(_ecdsa(ECDSA_PK, hash), _mockPq(PQ_KEY, hash)));
    }

    /// An ERC-7821 batch of one call. `maxFeePerGas = 0`, so the account needs no deposit.
    function _op(address to, bytes memory data) internal view returns (PackedUserOperation memory op) {
        Execution[] memory calls = new Execution[](1);
        calls[0] = Execution(to, 0, data);
        op.sender = address(account);
        op.nonce = ep.getNonce(address(account), 0);
        op.callData = abi.encodeCall(account.execute, (bytes32(bytes1(0x01)), abi.encode(calls)));
        op.accountGasLimits = bytes32((uint256(1_000_000) << 128) | 1_000_000);
    }

    function _handle(PackedUserOperation memory op) internal {
        PackedUserOperation[] memory ops = new PackedUserOperation[](1);
        ops[0] = op;
        vm.prank(bundler, bundler);
        ep.handleOps(ops, payable(bundler));
    }

    function _expectSignatureError() internal {
        vm.expectRevert(abi.encodeWithSelector(IEntryPoint.FailedOp.selector, 0, "AA24 signature error"));
    }

    // ── Hybrid AND ────────────────────────────────────────────────────────────

    function test_bothSigners_executeTheCall() public {
        PackedUserOperation memory op = _op(address(target), abi.encodeCall(CallTarget.set, (7)));
        op.signature = _bothSign(ep.getUserOpHash(op));
        _handle(op);

        assertEq(target.value(), 7);
        assertEq(target.lastCaller(), address(account));
    }

    function test_eitherSignerAlone_isRefused() public {
        PackedUserOperation memory op = _op(address(target), abi.encodeCall(CallTarget.set, (7)));
        bytes32 hash = ep.getUserOpHash(op);

        op.signature = abi.encode(_one(ecdsaSigner), _one(_ecdsa(ECDSA_PK, hash)));
        _expectSignatureError();
        _handle(op);

        op.signature = abi.encode(_one(pqSigner), _one(_mockPq(PQ_KEY, hash)));
        _expectSignatureError();
        _handle(op);

        // One signer twice does not make two.
        op.signature = abi.encode(_two(ecdsaSigner, ecdsaSigner), _two(_ecdsa(ECDSA_PK, hash), _ecdsa(ECDSA_PK, hash)));
        _expectSignatureError();
        _handle(op);

        // A stranger's key in place of the post-quantum one.
        bytes memory foreign = abi.encodePacked(address(verifier), keccak256("foreign"));
        op.signature =
            abi.encode(_two(ecdsaSigner, foreign), _two(_ecdsa(ECDSA_PK, hash), _mockPq(keccak256("foreign"), hash)));
        _expectSignatureError();
        _handle(op);

        assertEq(target.value(), 0);
    }

    function test_constructor_needsTwoSigners() public {
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.TooFewSigners.selector, 1));
        new RegistryAccount(OzIEntryPoint(address(ep)), _one(ecdsaSigner), "", 0);
        vm.expectRevert(RegistryAccount.ZeroEntryPoint.selector);
        new RegistryAccount(OzIEntryPoint(address(0)), _two(ecdsaSigner, pqSigner), "", 0);
        assertEq(account.threshold(), 2);
        assertEq(account.getSignerCount(), 2);
    }

    // ── Rotation ──────────────────────────────────────────────────────────────

    function test_rotation_replacesASignerAndKeepsTheAddress() public {
        uint256 newPk = 0xEC2;
        bytes memory next = abi.encodePacked(vm.addr(newPk));
        bytes memory proof = _ecdsa(newPk, account.enrolmentDigest(next));
        PackedUserOperation memory op = _op(
            address(account),
            abi.encodeCall(RegistryAccount.rotateSigners, (_one(ecdsaSigner), _one(next), _one(proof)))
        );
        op.signature = _bothSign(ep.getUserOpHash(op));
        _handle(op);

        assertFalse(account.isSigner(ecdsaSigner));
        assertTrue(account.isSigner(next));
        assertEq(account.threshold(), 2);

        PackedUserOperation memory stale = _op(address(target), abi.encodeCall(CallTarget.set, (1)));
        stale.signature = _bothSign(ep.getUserOpHash(stale));
        _expectSignatureError();
        _handle(stale);

        PackedUserOperation memory fresh = _op(address(target), abi.encodeCall(CallTarget.set, (2)));
        bytes32 hash = ep.getUserOpHash(fresh);
        fresh.signature = abi.encode(_two(next, pqSigner), _two(_ecdsa(newPk, hash), _mockPq(PQ_KEY, hash)));
        _handle(fresh);
        assertEq(target.value(), 2);
    }

    function test_rotation_refusesASignerThatDoesNotSign() public {
        bytes memory next = abi.encodePacked(vm.addr(0xEC2));
        bytes memory proofByAnotherKey = _ecdsa(0xBAD, account.enrolmentDigest(next));
        vm.prank(address(account));
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.EnrolmentNotProven.selector, next));
        account.rotateSigners(_one(ecdsaSigner), _one(next), _one(proofByAnotherKey));

        vm.prank(address(account));
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.ProofCountMismatch.selector, 1, 0));
        account.rotateSigners(_one(ecdsaSigner), _one(next), new bytes[](0));
    }

    function test_rotation_keepsAtLeastTwoSignersAndKnowsWhatItRemoves() public {
        vm.startPrank(address(account));
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.TooFewSigners.selector, 1));
        account.rotateSigners(_one(pqSigner), new bytes[](0), new bytes[](0));

        bytes memory next = abi.encodePacked(vm.addr(0xEC2));
        bytes memory proof = _ecdsa(0xEC2, account.enrolmentDigest(next));
        bytes memory unknown = abi.encodePacked(address(0xDEAD));
        vm.expectRevert(
            abi.encodeWithSelector(MultiSignerERC7913.MultiSignerERC7913NonexistentSigner.selector, unknown)
        );
        account.rotateSigners(_one(unknown), _one(next), _one(proof));
        vm.stopPrank();
    }

    function test_rotation_isOnlyForTheAccountItself() public {
        vm.expectRevert(abi.encodeWithSelector(OzAccount.AccountUnauthorized.selector, address(this)));
        account.rotateSigners(new bytes[](0), new bytes[](0), new bytes[](0));
    }

    function test_execute_isNotOpenToOutsiders() public {
        Execution[] memory calls = new Execution[](1);
        calls[0] = Execution(address(target), 0, abi.encodeCall(CallTarget.set, (1)));
        vm.expectRevert(abi.encodeWithSelector(OzAccount.AccountUnauthorized.selector, address(this)));
        account.execute(bytes32(bytes1(0x01)), abi.encode(calls));
    }

    // ── Signed execution ──────────────────────────────────────────────────────

    address relayer = address(0x6A5);

    function _calls(address to, bytes memory data) internal pure returns (bytes memory) {
        Execution[] memory calls = new Execution[](1);
        calls[0] = Execution(to, 0, data);
        return abi.encode(calls);
    }

    function _authorize(address submitter, bytes memory calls, uint256 nonce, uint48 validUntil)
        internal
        view
        returns (bytes memory)
    {
        return _bothSign(account.executionDigest(submitter, calls, nonce, validUntil));
    }

    function test_executeSigned_runsTheBatchAsTheAccount() public {
        bytes memory calls = _calls(address(target), abi.encodeCall(CallTarget.set, (7)));
        uint48 until = uint48(block.timestamp);
        bytes memory signature = _authorize(relayer, calls, 500, until);

        assertFalse(account.hasRunSignedExecution());
        vm.expectEmit(address(account));
        emit RegistryAccount.SignedExecution(500, relayer);
        vm.prank(relayer);
        account.executeSigned(calls, 500, until, signature);

        assertEq(target.value(), 7);
        assertEq(target.lastCaller(), address(account));
        assertTrue(account.isExecutionNonceUsed(500));
        assertFalse(account.isExecutionNonceUsed(499));
        assertTrue(account.hasRunSignedExecution());

        // Unordered: a lower number that was never used still runs.
        bytes memory more = _calls(address(target), abi.encodeCall(CallTarget.set, (8)));
        bytes memory moreSignature = _authorize(relayer, more, 3, until);
        vm.prank(relayer);
        account.executeSigned(more, 3, until, moreSignature);
        assertEq(target.value(), 8);
    }

    function test_executeSigned_isForTheNamedSenderOnceAndInTime() public {
        bytes memory calls = _calls(address(target), abi.encodeCall(CallTarget.set, (7)));
        uint48 until = uint48(block.timestamp + 1 hours);
        bytes memory signature = _authorize(relayer, calls, 1, until);

        // Somebody who saw it in the mempool cannot send it.
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        account.executeSigned(calls, 1, until, signature);

        // Neither the calls, the nonce nor the expiry can be changed.
        bytes memory other = _calls(address(target), abi.encodeCall(CallTarget.set, (666)));
        vm.startPrank(relayer);
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        account.executeSigned(other, 1, until, signature);
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        account.executeSigned(calls, 2, until, signature);
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        account.executeSigned(calls, 1, until + 1, signature);

        account.executeSigned(calls, 1, until, signature);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.ExecutionNonceUsed.selector, 1));
        account.executeSigned(calls, 1, until, signature);

        bytes memory late = _authorize(relayer, calls, 2, until);
        vm.warp(uint256(until) + 1);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.ExpiredExecution.selector, until));
        account.executeSigned(calls, 2, until, late);
        vm.stopPrank();
    }

    function test_executeSigned_needsEverySigner() public {
        bytes memory calls = _calls(address(target), abi.encodeCall(CallTarget.set, (7)));
        uint48 until = uint48(block.timestamp);
        bytes32 digest = account.executionDigest(relayer, calls, 1, until);

        vm.startPrank(relayer);
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        account.executeSigned(calls, 1, until, abi.encode(_one(ecdsaSigner), _one(_ecdsa(ECDSA_PK, digest))));
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        account.executeSigned(calls, 1, until, abi.encode(_one(pqSigner), _one(_mockPq(PQ_KEY, digest))));
        vm.stopPrank();
        assertFalse(account.isExecutionNonceUsed(1));
    }

    /// A failed call fails the transaction, so the sender sees it and the nonce is still free.
    function test_executeSigned_bubblesUpAFailedCall() public {
        bytes memory calls = _calls(address(target), abi.encodeCall(CallTarget.refuse, (9)));
        uint48 until = uint48(block.timestamp);
        bytes memory signature = _authorize(relayer, calls, 1, until);

        vm.prank(relayer);
        vm.expectRevert(abi.encodeWithSelector(CallTarget.Refused.selector, 9));
        account.executeSigned(calls, 1, until, signature);
        assertFalse(account.isExecutionNonceUsed(1));
    }

    function test_executeSigned_canRotateTheSigners() public {
        uint256 newPk = 0xEC2;
        bytes memory next = abi.encodePacked(vm.addr(newPk));
        bytes memory calls = _calls(
            address(account),
            abi.encodeCall(
                RegistryAccount.rotateSigners,
                (_one(ecdsaSigner), _one(next), _one(_ecdsa(newPk, account.enrolmentDigest(next))))
            )
        );
        uint48 until = uint48(block.timestamp);
        bytes memory signature = _authorize(relayer, calls, 1, until);
        vm.prank(relayer);
        account.executeSigned(calls, 1, until, signature);

        assertTrue(account.isSigner(next));
        assertFalse(account.isSigner(ecdsaSigner));
    }

    /// What the backend sends when the account is attached: the account calls itself with nothing.
    function test_executeSigned_acceptsTheNoOpThatProvesTheKeys() public {
        bytes memory calls = _calls(address(account), "");
        uint48 until = uint48(block.timestamp);
        bytes memory signature = _authorize(relayer, calls, 1, until);
        vm.prank(relayer);
        account.executeSigned(calls, 1, until, signature);
        assertTrue(account.hasRunSignedExecution());
    }

    // ── ERC-1271 ──────────────────────────────────────────────────────────────

    function test_isValidSignature_needsBothAndIsBoundToThisAccount() public {
        bytes32 message = keccak256("bind this wallet");
        bytes memory signature = _bothSign(account.messageDigest(message));
        assertEq(account.isValidSignature(message, signature), IERC1271.isValidSignature.selector);

        // The raw hash is not what is signed.
        assertEq(account.isValidSignature(message, _bothSign(message)), bytes4(0xffffffff));

        // The same keys on another account: the signature does not carry over.
        RegistryAccount twin = new RegistryAccount(OzIEntryPoint(address(ep)), _two(ecdsaSigner, pqSigner), "", 0);
        assertEq(twin.isValidSignature(message, signature), bytes4(0xffffffff));
    }

    // ── EIP-7702 ──────────────────────────────────────────────────────────────

    /// An EOA that delegates to an instance runs the code against its own empty storage.
    function test_delegatingEoa_cannotBeDrivenByAnEmptySignatureSet() public {
        address payable eoa = payable(vm.addr(0x7702));
        vm.etch(eoa, address(account).code);
        bytes memory nothing = abi.encode(new bytes[](0), new bytes[](0));

        assertEq(RegistryAccount(eoa).threshold(), 0);
        assertEq(RegistryAccount(eoa).isValidSignature(keccak256("x"), nothing), bytes4(0xffffffff));

        PackedUserOperation memory op = _op(address(target), abi.encodeCall(CallTarget.set, (666)));
        op.sender = eoa;
        op.nonce = ep.getNonce(eoa, 0);
        op.signature = nothing;
        _expectSignatureError();
        _handle(op);

        bytes memory calls = _calls(address(target), abi.encodeCall(CallTarget.set, (666)));
        vm.expectRevert(RegistryAccount.InvalidExecutionSignature.selector);
        RegistryAccount(eoa).executeSigned(calls, 1, uint48(block.timestamp), nothing);
    }

    function test_acceptsSafeTransfers() public {
        Collectible nft = new Collectible();
        nft.mint(address(account), 1);
        assertEq(nft.ownerOf(1), address(account));
    }
}
