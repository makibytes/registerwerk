// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import {Account} from "@openzeppelin/contracts/account/Account.sol";
import {ERC7821} from "@openzeppelin/contracts/account/extensions/draft-ERC7821.sol";
import {IEntryPoint} from "@openzeppelin/contracts/interfaces/IERC4337.sol";
import {IERC1271} from "@openzeppelin/contracts/interfaces/IERC1271.sol";
import {ERC1155Holder} from "@openzeppelin/contracts/token/ERC1155/utils/ERC1155Holder.sol";
import {ERC721Holder} from "@openzeppelin/contracts/token/ERC721/utils/ERC721Holder.sol";
import {EIP712} from "@openzeppelin/contracts/utils/cryptography/EIP712.sol";
import {SignatureChecker} from "@openzeppelin/contracts/utils/cryptography/SignatureChecker.sol";
import {AbstractSigner} from "@openzeppelin/contracts/utils/cryptography/signers/AbstractSigner.sol";
import {MultiSignerERC7913} from "@openzeppelin/contracts/utils/cryptography/signers/MultiSignerERC7913.sol";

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
///         **There is no recovery path.** Losing one signer's private key locks the account for good
///         and its roles with it. Keep both keys in custody that can be backed up (HSM or KMS), and
///         treat a recovery arrangement as a separate decision: whatever can override the signers is
///         as powerful as they are.
///
/// @dev The signature of a UserOperation, and of {isValidSignature}, is
///      `abi.encode(bytes[] signers, bytes[] signatures)` (OpenZeppelin `MultiSignerERC7913`).
///      The entry point validates the signature over `userOpHash`, which already names this
///      account, the chain and the entry point. ERC-1271 messages and signer enrolments are wrapped
///      in this account's EIP-712 domain, so a signature made for one account is no signature of
///      another one that shares its keys.
///
///      A post-quantum signature check costs about 0.8M gas. ERC-7562 caps verification gas at
///      500k, so public bundlers will not carry this account's operations: the operator submits them
///      itself (`EntryPoint.handleOps` from a gas-paying key that holds no authority).
contract RegistryAccount is Account, MultiSignerERC7913, ERC7821, EIP712, IERC1271, ERC721Holder, ERC1155Holder {
    uint256 public constant MIN_SIGNERS = 2;

    bytes32 private constant MESSAGE_TYPEHASH = keccak256("RegistryAccountMessage(bytes32 hash)");
    bytes32 private constant ENROLMENT_TYPEHASH = keccak256("RegistryAccountEnrolment(bytes signer)");

    IEntryPoint private immutable _entryPoint;

    error ZeroEntryPoint();
    error TooFewSigners(uint256 signers);
    error ProofCountMismatch(uint256 signers, uint256 proofs);
    /// @notice An added signer did not sign its {enrolmentDigest}.
    error EnrolmentNotProven(bytes signer);

    constructor(IEntryPoint entryPoint_, bytes[] memory signers_)
        MultiSignerERC7913(signers_, uint64(signers_.length))
        EIP712("RegistryAccount", "1")
    {
        if (address(entryPoint_) == address(0)) {
            revert ZeroEntryPoint();
        }
        if (signers_.length < MIN_SIGNERS) revert TooFewSigners(signers_.length);
        _entryPoint = entryPoint_;
    }

    /// @inheritdoc Account
    function entryPoint() public view virtual override returns (IEntryPoint) {
        return _entryPoint;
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
            if (!SignatureChecker.isValidSignatureNow(add[i], enrolmentDigest(add[i]), proofs[i])) {
                revert EnrolmentNotProven(add[i]);
            }
        }
        _addSigners(add);
        uint256 remaining = getSignerCount() - remove.length;
        if (remaining < MIN_SIGNERS) revert TooFewSigners(remaining);
        _setThreshold(uint64(remaining));
        _removeSigners(remove); // reverts on a signer that is not there, so `remaining` holds
    }

    /// @notice What a new signer signs to be added with {rotateSigners}.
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
