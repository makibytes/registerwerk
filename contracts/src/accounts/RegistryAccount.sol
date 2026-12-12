// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import {Account} from "@openzeppelin/contracts/account/Account.sol";
import {ERC7821} from "@openzeppelin/contracts/account/extensions/draft-ERC7821.sol";
import {ERC7579Utils} from "@openzeppelin/contracts/account/utils/draft-ERC7579Utils.sol";
import {IEntryPoint} from "@openzeppelin/contracts/interfaces/IERC4337.sol";
import {IERC1271} from "@openzeppelin/contracts/interfaces/IERC1271.sol";
import {ERC1155Holder} from "@openzeppelin/contracts/token/ERC1155/utils/ERC1155Holder.sol";
import {ERC721Holder} from "@openzeppelin/contracts/token/ERC721/utils/ERC721Holder.sol";
import {EIP712} from "@openzeppelin/contracts/utils/cryptography/EIP712.sol";
import {SignatureChecker} from "@openzeppelin/contracts/utils/cryptography/SignatureChecker.sol";
import {AbstractSigner} from "@openzeppelin/contracts/utils/cryptography/signers/AbstractSigner.sol";
import {MultiSignerERC7913} from "@openzeppelin/contracts/utils/cryptography/signers/MultiSignerERC7913.sol";
import {BitMaps} from "@openzeppelin/contracts/utils/structs/BitMaps.sol";

/// @title RegistryAccount
/// @notice The ERC-4337 smart account that holds the registry's on-chain authority (token owner and
///         agent, ecosystem operator, claim issuer owner) instead of a single ECDSA key.
///
///         **Every signer has to sign** (N of N, at least two). With one ECDSA signer and one
///         post-quantum ERC-7913 signer that is a hybrid: forging an operation needs both, so it
///         stays safe as long as either scheme does. There is deliberately no lower threshold — a
///         "two of three" set could be satisfied by two signers of the same broken family.
///
///         **The scheme is not the account's business.** A signer is ERC-7913 bytes: a 20-byte
///         address (ECDSA or ERC-1271) or `verifier ‖ public key`. Moving to another algorithm is
///         {rotateSigners}; the account keeps its address, so no role on any contract moves.
///
///         **Recovery.** Since every signer is required, one lost key would lock the account and its
///         roles for good. A separate **recovery key** may therefore replace the signers, but only
///         {proposeRecovery} and, after the account's delay, {executeRecovery}. During that delay the
///         signers can {cancelRecovery}. The recovery key is as powerful as the signers together
///         whenever nobody watches: keep it apart from them, offline, make it post-quantum, and act
///         on {RecoveryProposed}. An account without a recovery key cannot be recovered at all.
///
///         **Two ways in.** A UserOperation through the entry point, or {executeSigned}: an ordinary
///         transaction that carries the signers' signature over a batch of calls. The second needs no
///         bundler and no deposit, and a call that fails makes the whole transaction fail, so the
///         sender sees it in the estimate and in the receipt. The registry backend uses it.
///
/// @dev The signature of a UserOperation, of {executeSigned} and of {isValidSignature} is
///      `abi.encode(bytes[] signers, bytes[] signatures)` (OpenZeppelin `MultiSignerERC7913`).
///      The entry point validates the signature over `userOpHash`, which already names this
///      account, the chain and the entry point. ERC-1271 messages and signer enrolments are wrapped
///      in this account's EIP-712 domain, so a signature made for one account is no signature of
///      another one that shares its keys.
///
///      A post-quantum signature check costs about 0.8M gas. ERC-7562 caps verification gas at
///      500k, so public bundlers will not carry this account's operations: the operator submits them
///      itself, from a gas-paying key that holds no authority.
contract RegistryAccount is Account, MultiSignerERC7913, ERC7821, EIP712, IERC1271, ERC721Holder, ERC1155Holder {
    using ERC7579Utils for bytes;
    using BitMaps for BitMaps.BitMap;

    uint256 public constant MIN_SIGNERS = 2;
    /// @notice The shortest wait between proposing a recovery and executing it: the time the signers
    ///         have to notice and refuse one.
    uint32 public constant MIN_RECOVERY_DELAY = 1 days;
    uint32 public constant MAX_RECOVERY_DELAY = 180 days;

    bytes32 private constant MESSAGE_TYPEHASH = keccak256("RegistryAccountMessage(bytes32 hash)");
    bytes32 private constant ENROLMENT_TYPEHASH = keccak256("RegistryAccountEnrolment(bytes signer)");
    bytes32 private constant RECOVERY_TYPEHASH = keccak256("RegistryAccountRecovery(bytes32 signers,uint64 nonce)");
    bytes32 private constant RECOVERY_KEY_TYPEHASH =
        keccak256("RegistryAccountRecoveryKey(bytes signer,uint32 delay,uint64 nonce)");
    bytes32 private constant EXECUTION_TYPEHASH =
        keccak256("RegistryAccountExecution(address submitter,bytes32 calls,uint256 nonce,uint48 validUntil)");

    IEntryPoint private immutable _entryPoint;

    /// @dev Nonces of {executeSigned}. Unordered, so a transaction that never gets mined blocks none
    ///      after it; consecutive numbers share a storage slot, which keeps them cheap.
    BitMaps.BitMap private _executionNonces;

    /// @notice True once a signed execution has run: the chain has then accepted every signer's signature
    ///         in a transaction, which is what a handover of roles asks for before it moves them here.
    bool public hasRunSignedExecution;

    bytes private _recoveryKey; // ERC-7913, empty: no recovery
    uint32 private _recoveryDelay;
    uint48 private _recoveryDueAt;
    uint64 private _recoveryNonce; // a recovery signature is good for one value of it
    bytes32 private _proposedSigners; // keccak256(abi.encode(bytes[])), zero: nothing proposed

    error ZeroEntryPoint();
    error TooFewSigners(uint256 signers);
    error ProofCountMismatch(uint256 signers, uint256 proofs);
    /// @notice An added signer did not sign its {enrolmentDigest}.
    error EnrolmentNotProven(bytes signer);
    error ExpiredExecution(uint48 validUntil);
    error ExecutionNonceUsed(uint256 nonce);
    /// @notice The signature is not every signer's over this batch, sender, nonce and expiry.
    error InvalidExecutionSignature();

    /// @notice The recovery key is shorter than 20 bytes or one of the signers.
    error InvalidRecoveryKey(bytes signer);
    error InvalidRecoveryDelay(uint32 delay);
    error NoRecoveryKey();
    error InvalidRecoverySignature();
    error NoRecoveryProposed();
    error RecoveryNotDue(uint48 dueAt);
    /// @notice These are not the signers that were proposed.
    error RecoveryMismatch();
    error DuplicateSigner(bytes signer);

    event SignedExecution(uint256 indexed nonce, address indexed submitter);
    event RecoveryKeySet(bytes signer, uint32 delay);
    event RecoveryProposed(bytes32 indexed signersHash, uint48 dueAt, bytes[] signers);
    event RecoveryCancelled(bytes32 indexed signersHash);
    event RecoveryExecuted(bytes32 indexed signersHash);

    /// @param recoveryKey_ ERC-7913 key that may replace the signers, or empty for no recovery.
    /// @param recoveryDelay_ Seconds between proposing and executing a recovery; 0 without a key.
    constructor(IEntryPoint entryPoint_, bytes[] memory signers_, bytes memory recoveryKey_, uint32 recoveryDelay_)
        MultiSignerERC7913(signers_, uint64(signers_.length))
        EIP712("RegistryAccount", "1")
    {
        if (address(entryPoint_) == address(0)) {
            revert ZeroEntryPoint();
        }
        if (signers_.length < MIN_SIGNERS) revert TooFewSigners(signers_.length);
        _entryPoint = entryPoint_;
        if (recoveryKey_.length != 0 || recoveryDelay_ != 0) _storeRecoveryKey(recoveryKey_, recoveryDelay_);
    }

    /// @inheritdoc Account
    function entryPoint() public view virtual override returns (IEntryPoint) {
        return _entryPoint;
    }

    /// @notice Runs a batch of calls that every signer signed. The signature names the sender, so
    ///         nobody who sees the transaction can send it themselves, and a transaction its sender
    ///         replaced stays cancelled.
    /// @param executionData `abi.encode(Execution[])`, as for {execute} in batch mode.
    /// @param nonce Any number not used before, see {isExecutionNonceUsed}.
    /// @param validUntil Last block timestamp at which the batch may run.
    function executeSigned(bytes calldata executionData, uint256 nonce, uint48 validUntil, bytes calldata signature)
        external
    {
        if (block.timestamp > validUntil) revert ExpiredExecution(validUntil);
        if (_executionNonces.get(nonce)) revert ExecutionNonceUsed(nonce);
        bytes32 digest = executionDigest(msg.sender, executionData, nonce, validUntil);
        if (!_rawSignatureValidation(digest, signature)) revert InvalidExecutionSignature();
        _executionNonces.set(nonce);
        if (!hasRunSignedExecution) hasRunSignedExecution = true;
        emit SignedExecution(nonce, msg.sender);
        executionData.execBatch(ERC7579Utils.EXECTYPE_DEFAULT);
    }

    /// @notice What the signers sign for {executeSigned}.
    function executionDigest(address submitter, bytes calldata executionData, uint256 nonce, uint48 validUntil)
        public
        view
        returns (bytes32)
    {
        return _hashTypedDataV4(
            keccak256(abi.encode(EXECUTION_TYPEHASH, submitter, keccak256(executionData), nonce, validUntil))
        );
    }

    function isExecutionNonceUsed(uint256 nonce) external view returns (bool) {
        return _executionNonces.get(nonce);
    }

    /// @notice Removes and adds signers in one step; all signers of the resulting set are required
    ///         from then on. Callable only by the account itself, i.e. by an operation that all
    ///         current signers signed.
    /// @param remove Signers to drop, exactly as stored.
    /// @param add Signers to add.
    /// @param proofs One signature per added signer over {enrolmentDigest}: since every signer is
    ///        required, adding a key that cannot sign (a typo, the wrong verifier) would lock the
    ///        account.
    function rotateSigners(bytes[] calldata remove, bytes[] calldata add, bytes[] calldata proofs)
        external
        onlyEntryPointOrSelf
    {
        if (add.length != proofs.length) revert ProofCountMismatch(add.length, proofs.length);
        for (uint256 i = 0; i < add.length; ++i) {
            if (_isRecoveryKey(add[i])) revert InvalidRecoveryKey(add[i]);
            if (!SignatureChecker.isValidSignatureNow(add[i], enrolmentDigest(add[i]), proofs[i])) {
                revert EnrolmentNotProven(add[i]);
            }
        }
        _dropProposal(); // the signers can act: whatever was proposed to replace them is moot
        ++_recoveryNonce;
        _addSigners(add);
        uint256 remaining = getSignerCount() - remove.length;
        if (remaining < MIN_SIGNERS) revert TooFewSigners(remaining);
        _setThreshold(uint64(remaining));
        _removeSigners(remove); // reverts on a signer that is not there, so `remaining` holds
    }

    // ── Recovery ─────────────────────────────────────────────────────────────

    /// @notice The recovery key (empty: none), its delay, and the number the next recovery signature is over.
    function recovery() external view returns (bytes memory key, uint32 delay, uint64 nonce) {
        return (_recoveryKey, _recoveryDelay, _recoveryNonce);
    }

    /// @notice What is proposed to replace the signers, and from when it can be executed. Zero: nothing.
    function proposedRecovery() external view returns (bytes32 signersHash, uint48 dueAt) {
        return (_proposedSigners, _recoveryDueAt);
    }

    /// @notice Sets, replaces or (with an empty key and no delay) removes the recovery key. Callable only by
    ///         the account itself. Drops a proposed recovery.
    /// @param proof The new key's signature over {recoveryKeyDigest}: a recovery key nobody holds would be
    ///        found out when it is needed.
    function setRecoveryKey(bytes calldata key, uint32 delay, bytes calldata proof) external onlyEntryPointOrSelf {
        if (key.length != 0 && !SignatureChecker.isValidSignatureNow(key, recoveryKeyDigest(key, delay), proof)) {
            revert EnrolmentNotProven(key);
        }
        _storeRecoveryKey(key, delay);
    }

    /// @notice Announces that `signers` are to replace the current ones. Anyone may send it; what counts is the
    ///         recovery key's signature over {recoveryDigest}. A new proposal replaces the previous one and
    ///         starts the delay again.
    /// @param signers The complete new set, all of them required from then on.
    /// @param proofs Each new signer's signature over its {enrolmentDigest}.
    function proposeRecovery(bytes[] calldata signers, bytes[] calldata proofs, bytes calldata signature) external {
        if (_recoveryKey.length == 0) revert NoRecoveryKey();
        if (signers.length < MIN_SIGNERS) revert TooFewSigners(signers.length);
        if (signers.length != proofs.length) revert ProofCountMismatch(signers.length, proofs.length);
        for (uint256 i = 0; i < signers.length; ++i) {
            bytes calldata signer = signers[i];
            if (signer.length < 20 || _isRecoveryKey(signer)) revert InvalidRecoveryKey(signer);
            for (uint256 j = 0; j < i; ++j) {
                if (keccak256(signers[j]) == keccak256(signer)) revert DuplicateSigner(signer);
            }
            if (!SignatureChecker.isValidSignatureNow(signer, enrolmentDigest(signer), proofs[i])) {
                revert EnrolmentNotProven(signer);
            }
        }
        if (!SignatureChecker.isValidSignatureNow(_recoveryKey, recoveryDigest(signers), signature)) {
            revert InvalidRecoverySignature();
        }
        bytes32 signersHash = keccak256(abi.encode(signers));
        uint48 dueAt = uint48(block.timestamp) + _recoveryDelay;
        _proposedSigners = signersHash;
        _recoveryDueAt = dueAt;
        ++_recoveryNonce;
        emit RecoveryProposed(signersHash, dueAt, signers);
    }

    /// @notice Puts the proposed signers in place once the delay has passed. Anyone may send it.
    function executeRecovery(bytes[] calldata signers) external {
        bytes32 signersHash = _proposedSigners;
        if (signersHash == bytes32(0)) revert NoRecoveryProposed();
        if (block.timestamp < _recoveryDueAt) revert RecoveryNotDue(_recoveryDueAt);
        if (keccak256(abi.encode(signers)) != signersHash) revert RecoveryMismatch();
        delete _proposedSigners;
        delete _recoveryDueAt;
        _replaceSigners(signers);
        emit RecoveryExecuted(signersHash);
    }

    /// @notice Refuses a proposed recovery. Callable only by the account itself, i.e. by all current signers.
    ///         Whoever proposed it still holds the recovery key: replace that key next.
    function cancelRecovery() external onlyEntryPointOrSelf {
        if (_proposedSigners == bytes32(0)) revert NoRecoveryProposed();
        _dropProposal();
    }

    /// @notice What the recovery key signs for {proposeRecovery}.
    function recoveryDigest(bytes[] calldata signers) public view returns (bytes32) {
        return
            _hashTypedDataV4(keccak256(abi.encode(RECOVERY_TYPEHASH, keccak256(abi.encode(signers)), _recoveryNonce)));
    }

    /// @notice What a new recovery key signs for {setRecoveryKey}.
    function recoveryKeyDigest(bytes calldata key, uint32 delay) public view returns (bytes32) {
        return _hashTypedDataV4(keccak256(abi.encode(RECOVERY_KEY_TYPEHASH, keccak256(key), delay, _recoveryNonce)));
    }

    function _storeRecoveryKey(bytes memory key, uint32 delay) private {
        if (key.length == 0) {
            if (delay != 0) revert InvalidRecoveryDelay(delay);
        } else {
            if (key.length < 20 || isSigner(key)) revert InvalidRecoveryKey(key);
            if (delay < MIN_RECOVERY_DELAY || delay > MAX_RECOVERY_DELAY) revert InvalidRecoveryDelay(delay);
        }
        _dropProposal();
        ++_recoveryNonce;
        _recoveryKey = key;
        _recoveryDelay = delay;
        emit RecoveryKeySet(key, delay);
    }

    function _dropProposal() private {
        bytes32 signersHash = _proposedSigners;
        if (signersHash == bytes32(0)) return;
        delete _proposedSigners;
        delete _recoveryDueAt;
        emit RecoveryCancelled(signersHash);
    }

    function _isRecoveryKey(bytes calldata signer) private view returns (bool) {
        return _recoveryKey.length == signer.length && keccak256(_recoveryKey) == keccak256(signer);
    }

    /// @dev Makes `next`, which has no duplicates, the signers, all of them required.
    function _replaceSigners(bytes[] calldata next) private {
        bytes[] memory previous = getSigners(0, type(uint64).max);
        bytes[] memory one = new bytes[](1);
        for (uint256 i = 0; i < next.length; ++i) {
            if (!isSigner(next[i])) {
                one[0] = next[i];
                _addSigners(one);
            }
        }
        _setThreshold(uint64(next.length));
        for (uint256 i = 0; i < previous.length; ++i) {
            bool kept;
            for (uint256 j = 0; j < next.length && !kept; ++j) {
                kept = keccak256(next[j]) == keccak256(previous[i]);
            }
            if (!kept) {
                one[0] = previous[i];
                _removeSigners(one);
            }
        }
    }

    // ── Digests ──────────────────────────────────────────────────────────────

    /// @notice What a new signer signs to be added with {rotateSigners} or {proposeRecovery}.
    function enrolmentDigest(bytes calldata signer) public view returns (bytes32) {
        return _hashTypedDataV4(keccak256(abi.encode(ENROLMENT_TYPEHASH, keccak256(signer))));
    }

    /// @notice What the signers sign for {isValidSignature}(`hash`, …).
    function messageDigest(bytes32 hash) public view returns (bytes32) {
        return _hashTypedDataV4(keccak256(abi.encode(MESSAGE_TYPEHASH, hash)));
    }

    /// @inheritdoc IERC1271
    function isValidSignature(bytes32 hash, bytes calldata signature) external view virtual returns (bytes4) {
        return _rawSignatureValidation(messageDigest(hash), signature)
            ? IERC1271.isValidSignature.selector
            : bytes4(0xffffffff);
    }

    /// @dev Refuses on empty storage. An EOA that delegates to a deployed instance (EIP-7702) runs
    ///      this code with no signers and a threshold of zero, which an empty signature set would
    ///      satisfy — anyone could then act as that EOA.
    function _rawSignatureValidation(bytes32 hash, bytes calldata signature)
        internal
        view
        virtual
        override(AbstractSigner, MultiSignerERC7913)
        returns (bool)
    {
        return threshold() >= MIN_SIGNERS && super._rawSignatureValidation(hash, signature);
    }

    /// @dev Lets a validated UserOperation drive {execute}, in addition to the account itself.
    function _erc7821AuthorizedExecutor(address caller, bytes32 mode, bytes calldata executionData)
        internal
        view
        virtual
        override
        returns (bool)
    {
        return caller == address(entryPoint()) || super._erc7821AuthorizedExecutor(caller, mode, executionData);
    }
}
