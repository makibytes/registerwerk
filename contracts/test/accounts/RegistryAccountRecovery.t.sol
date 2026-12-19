// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Test.sol";
import {Execution} from "@openzeppelin/contracts/interfaces/draft-IERC7579.sol";
import {IEntryPoint as OzIEntryPoint} from "@openzeppelin/contracts/interfaces/IERC4337.sol";
import {RegistryAccount} from "../../src/accounts/RegistryAccount.sol";
import {MockERC7913Verifier} from "../crypto/mocks/MockERC7913Verifier.sol";

/// @notice The recovery path of {RegistryAccount}: a separate key may replace the signers after a delay that the
///         signers can use to refuse. The post-quantum keys are {MockERC7913Verifier} keys.
contract RegistryAccountRecoveryTest is Test {
    uint256 constant ECDSA_PK = 0xEC;
    uint256 constant NEW_ECDSA_PK = 0xEC2;
    bytes32 constant PQ_KEY = keccak256("pq-key");
    bytes32 constant NEW_PQ_KEY = keccak256("new-pq-key");
    bytes32 constant RECOVERY_KEY = keccak256("recovery-key");
    uint32 constant DELAY = 7 days;

    MockERC7913Verifier verifier;
    RegistryAccount account;

    bytes ecdsaSigner;
    bytes pqSigner;
    bytes recoveryKey;
    address relayer = address(0x5E4D);
    uint256 executionNonce;

    function setUp() public {
        verifier = new MockERC7913Verifier();
        ecdsaSigner = abi.encodePacked(vm.addr(ECDSA_PK));
        pqSigner = abi.encodePacked(address(verifier), PQ_KEY);
        recoveryKey = abi.encodePacked(address(verifier), RECOVERY_KEY);
        account = _deploy(recoveryKey, DELAY);
        vm.warp(1_000_000);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    function _deploy(bytes memory key, uint32 delay) internal returns (RegistryAccount) {
        return new RegistryAccount(OzIEntryPoint(address(0x4337)), _two(ecdsaSigner, pqSigner), key, delay);
    }

    function _two(bytes memory a, bytes memory b) internal pure returns (bytes[] memory list) {
        list = new bytes[](2);
        list[0] = a;
        list[1] = b;
    }

    function _ecdsa(uint256 pk, bytes32 hash) internal pure returns (bytes memory) {
        (uint8 v, bytes32 r, bytes32 s) = vm.sign(pk, hash);
        return abi.encodePacked(r, s, v);
    }

    function _mockPq(bytes32 key, bytes32 hash) internal pure returns (bytes memory) {
        return abi.encodePacked(keccak256(abi.encode(abi.encodePacked(key), hash)));
    }

    function _newSigners() internal view returns (bytes[] memory) {
        return _two(abi.encodePacked(vm.addr(NEW_ECDSA_PK)), abi.encodePacked(address(verifier), NEW_PQ_KEY));
    }

    function _newProofs() internal view returns (bytes[] memory) {
        bytes[] memory signers = _newSigners();
        return _two(
            _ecdsa(NEW_ECDSA_PK, account.enrolmentDigest(signers[0])),
            _mockPq(NEW_PQ_KEY, account.enrolmentDigest(signers[1]))
        );
    }

    function _recoverySignature(bytes[] memory signers) internal view returns (bytes memory) {
        return _mockPq(RECOVERY_KEY, account.recoveryDigest(signers));
    }

    function _propose() internal {
        bytes[] memory signers = _newSigners();
        bytes[] memory proofs = _newProofs();
        bytes memory signature = _recoverySignature(signers);
        vm.prank(relayer);
        account.proposeRecovery(signers, proofs, signature);
    }

    /// Calls the account as itself, signed by two keys; `refusal` is the revert data expected, if any.
    function _asAccount(uint256 ecdsaPk, bytes32 pqKey, bytes memory data, bytes memory refusal) internal {
        Execution[] memory calls = new Execution[](1);
        calls[0] = Execution(address(account), 0, data);
        bytes memory batch = abi.encode(calls);
        uint256 nonce = ++executionNonce;
        uint48 until = uint48(block.timestamp);
        bytes32 digest = account.executionDigest(relayer, batch, nonce, until);
        bytes memory signature = abi.encode(
            _two(abi.encodePacked(vm.addr(ecdsaPk)), abi.encodePacked(address(verifier), pqKey)),
            _two(_ecdsa(ecdsaPk, digest), _mockPq(pqKey, digest))
        );
        vm.prank(relayer);
        if (refusal.length != 0) vm.expectRevert(refusal);
        account.executeSigned(batch, nonce, until, signature);
    }

    function _asAccount(bytes memory data) internal {
        _asAccount(ECDSA_PK, PQ_KEY, data, "");
    }

    // ── Setting it up ─────────────────────────────────────────────────────────

    function test_constructor_storesTheKeyAndDelay() public view {
        (bytes memory key, uint32 delay,) = account.recovery();
        assertEq(key, recoveryKey);
        assertEq(delay, DELAY);
    }

    function test_constructor_refusesABadKeyOrDelay() public {
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.InvalidRecoveryDelay.selector, uint32(1)));
        _deploy("", 1);
        uint32 tooShort = account.MIN_RECOVERY_DELAY() - 1;
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.InvalidRecoveryDelay.selector, tooShort));
        _deploy(recoveryKey, tooShort);
        uint32 tooLong = account.MAX_RECOVERY_DELAY() + 1;
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.InvalidRecoveryDelay.selector, tooLong));
        _deploy(recoveryKey, tooLong);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.InvalidRecoveryKey.selector, pqSigner));
        _deploy(pqSigner, DELAY);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.InvalidRecoveryKey.selector, hex"1234"));
        _deploy(hex"1234", DELAY);
    }

    function test_withoutAKey_nothingCanBeProposed() public {
        account = _deploy("", 0);
        bytes[] memory signers = _newSigners();
        bytes[] memory proofs = _newProofs();
        vm.expectRevert(RegistryAccount.NoRecoveryKey.selector);
        account.proposeRecovery(signers, proofs, "");
    }

    function test_setRecoveryKey_isForTheAccountAlone() public {
        vm.prank(relayer);
        vm.expectRevert();
        account.setRecoveryKey("", 0, "");
    }

    function test_setRecoveryKey_needsTheNewKeysSignature_andRetiresTheOldKey() public {
        bytes32 next = keccak256("next-recovery-key");
        bytes memory key = abi.encodePacked(address(verifier), next);
        bytes memory wrong = _mockPq(RECOVERY_KEY, account.recoveryKeyDigest(key, DELAY));
        _asAccount(
            ECDSA_PK,
            PQ_KEY,
            abi.encodeCall(RegistryAccount.setRecoveryKey, (key, DELAY, wrong)),
            abi.encodeWithSelector(RegistryAccount.EnrolmentNotProven.selector, key)
        );

        bytes memory proof = _mockPq(next, account.recoveryKeyDigest(key, DELAY));
        _asAccount(abi.encodeCall(RegistryAccount.setRecoveryKey, (key, DELAY, proof)));
        (bytes memory stored,,) = account.recovery();
        assertEq(stored, key);

        bytes[] memory signers = _newSigners();
        bytes[] memory proofs = _newProofs();
        bytes memory old = _recoverySignature(signers);
        vm.expectRevert(RegistryAccount.InvalidRecoverySignature.selector);
        account.proposeRecovery(signers, proofs, old);
    }

    function test_setRecoveryKey_canRemoveIt_andDropsAProposal() public {
        _propose();
        _asAccount(abi.encodeCall(RegistryAccount.setRecoveryKey, ("", 0, "")));
        (bytes32 proposed,) = account.proposedRecovery();
        assertEq(proposed, bytes32(0));
        vm.warp(block.timestamp + DELAY);
        vm.expectRevert(RegistryAccount.NoRecoveryProposed.selector);
        account.executeRecovery(_newSigners());
    }

    // ── Recovering ────────────────────────────────────────────────────────────

    function test_afterTheDelay_theNewSignersTakeOver() public {
        bytes[] memory signers = _newSigners();
        vm.expectEmit(address(account));
        emit RegistryAccount.RecoveryProposed(keccak256(abi.encode(signers)), uint48(block.timestamp) + DELAY, signers);
        _propose();

        vm.warp(block.timestamp + DELAY);
        vm.expectEmit(address(account));
        emit RegistryAccount.RecoveryExecuted(keccak256(abi.encode(signers)));
        account.executeRecovery(signers); // anyone

        assertEq(account.getSignerCount(), 2);
        assertEq(account.threshold(), 2);
        assertTrue(account.isSigner(signers[0]) && account.isSigner(signers[1]));
        assertFalse(account.isSigner(ecdsaSigner) || account.isSigner(pqSigner));
        (bytes32 proposed, uint48 dueAt) = account.proposedRecovery();
        assertEq(proposed, bytes32(0));
        assertEq(dueAt, 0);

        _asAccount(NEW_ECDSA_PK, NEW_PQ_KEY, "", "");
        _asAccount(ECDSA_PK, PQ_KEY, "", abi.encodeWithSelector(RegistryAccount.InvalidExecutionSignature.selector));
    }

    function test_onlyTheLostKeyCanBeReplaced() public {
        bytes[] memory signers = _two(ecdsaSigner, abi.encodePacked(address(verifier), NEW_PQ_KEY));
        bytes[] memory proofs = _two(
            _ecdsa(ECDSA_PK, account.enrolmentDigest(signers[0])),
            _mockPq(NEW_PQ_KEY, account.enrolmentDigest(signers[1]))
        );
        account.proposeRecovery(signers, proofs, _recoverySignature(signers));
        vm.warp(block.timestamp + DELAY);
        account.executeRecovery(signers);

        assertEq(account.getSignerCount(), 2);
        assertEq(account.threshold(), 2);
        assertFalse(account.isSigner(pqSigner));
        _asAccount(ECDSA_PK, NEW_PQ_KEY, "", "");
    }

    function test_notBeforeTheDelayHasPassed() public {
        _propose();
        (, uint48 dueAt) = account.proposedRecovery();
        vm.warp(dueAt - 1);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.RecoveryNotDue.selector, dueAt));
        account.executeRecovery(_newSigners());
    }

    function test_onlyWhatWasProposedCanBeExecuted() public {
        _propose();
        vm.warp(block.timestamp + DELAY);
        bytes[] memory other = _two(pqSigner, ecdsaSigner);
        vm.expectRevert(RegistryAccount.RecoveryMismatch.selector);
        account.executeRecovery(other);
    }

    function test_theSignersCanRefuse_andTheSignatureIsSpent() public {
        bytes[] memory signers = _newSigners();
        bytes memory signature = _recoverySignature(signers);
        _propose();

        _asAccount(abi.encodeCall(RegistryAccount.cancelRecovery, ()));

        vm.warp(block.timestamp + DELAY);
        vm.expectRevert(RegistryAccount.NoRecoveryProposed.selector);
        account.executeRecovery(signers);
        bytes[] memory proofs = _newProofs();
        vm.expectRevert(RegistryAccount.InvalidRecoverySignature.selector);
        account.proposeRecovery(signers, proofs, signature);
    }

    function test_cancelRecovery_isForTheAccountAlone() public {
        _propose();
        vm.prank(relayer);
        vm.expectRevert();
        account.cancelRecovery();
    }

    function test_aNewProposalStartsTheDelayAgain() public {
        _propose();
        vm.warp(block.timestamp + DELAY - 1);
        _propose();
        (, uint48 dueAt) = account.proposedRecovery();
        assertEq(dueAt, block.timestamp + DELAY);
    }

    function test_rotatingDropsAProposal_andCannotAddTheRecoveryKey() public {
        bytes[] memory signers = _newSigners();
        bytes memory signature = _recoverySignature(signers);
        _propose();

        bytes[] memory add = new bytes[](1);
        add[0] = recoveryKey;
        bytes[] memory proofs = new bytes[](1);
        proofs[0] = _mockPq(RECOVERY_KEY, account.enrolmentDigest(recoveryKey));
        _asAccount(
            ECDSA_PK,
            PQ_KEY,
            abi.encodeCall(RegistryAccount.rotateSigners, (new bytes[](0), add, proofs)),
            abi.encodeWithSelector(RegistryAccount.InvalidRecoveryKey.selector, recoveryKey)
        );

        add[0] = signers[1];
        proofs[0] = _mockPq(NEW_PQ_KEY, account.enrolmentDigest(signers[1]));
        bytes[] memory remove = new bytes[](1);
        remove[0] = pqSigner;
        _asAccount(abi.encodeCall(RegistryAccount.rotateSigners, (remove, add, proofs)));

        (bytes32 proposed,) = account.proposedRecovery();
        assertEq(proposed, bytes32(0));
        bytes[] memory newProofs = _newProofs();
        vm.expectRevert(RegistryAccount.InvalidRecoverySignature.selector);
        account.proposeRecovery(signers, newProofs, signature);
    }

    function test_refusesSignaturesOfTheSignersOrOfAnotherAccountsRecovery() public {
        bytes[] memory signers = _newSigners();
        bytes[] memory proofs = _newProofs();
        bytes memory bySigner = _mockPq(PQ_KEY, account.recoveryDigest(signers));
        vm.expectRevert(RegistryAccount.InvalidRecoverySignature.selector);
        account.proposeRecovery(signers, proofs, bySigner);

        RegistryAccount twin = _deploy(recoveryKey, DELAY);
        bytes memory forTwin = _mockPq(RECOVERY_KEY, twin.recoveryDigest(signers));
        vm.expectRevert(RegistryAccount.InvalidRecoverySignature.selector);
        account.proposeRecovery(signers, proofs, forTwin);
    }

    function test_refusesSignersThatDidNotEnrolOrRepeatOrAreTooFew() public {
        bytes[] memory signers = _newSigners();
        bytes[] memory proofs = _newProofs();
        bytes memory good = proofs[1];
        proofs[1] = _mockPq(PQ_KEY, account.enrolmentDigest(signers[1]));
        bytes memory signature = _recoverySignature(signers);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.EnrolmentNotProven.selector, signers[1]));
        account.proposeRecovery(signers, proofs, signature);

        bytes[] memory twice = _two(signers[1], signers[1]);
        bytes[] memory twiceProofs = _two(good, good);
        bytes memory twiceSignature = _recoverySignature(twice);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.DuplicateSigner.selector, signers[1]));
        account.proposeRecovery(twice, twiceProofs, twiceSignature);

        bytes[] memory one = new bytes[](1);
        one[0] = signers[1];
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.TooFewSigners.selector, uint256(1)));
        account.proposeRecovery(one, one, "");

        bytes[] memory withKey = _two(signers[0], recoveryKey);
        bytes[] memory withKeyProofs = _two(_newProofs()[0], good);
        vm.expectRevert(abi.encodeWithSelector(RegistryAccount.InvalidRecoveryKey.selector, recoveryKey));
        account.proposeRecovery(withKey, withKeyProofs, "");
    }

    /// An EOA delegating to an account (EIP-7702) has no recovery key in its storage.
    function test_aDelegatingEoaCannotBeRecovered() public {
        uint256 eoaKey = 0xE0A;
        address eoa = vm.addr(eoaKey);
        vm.signAndAttachDelegation(address(account), eoaKey);
        bytes[] memory signers = _newSigners();
        bytes[] memory proofs = _newProofs();
        vm.expectRevert(RegistryAccount.NoRecoveryKey.selector);
        RegistryAccount(payable(eoa)).proposeRecovery(signers, proofs, "");
    }
}
