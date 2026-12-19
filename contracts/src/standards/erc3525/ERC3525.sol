// SPDX-License-Identifier: MIT
// Minimal ERC-3525 base implementation.
// Based on the EIP-3525 authored by Solv Protocol (MIT licensed).
// Vendored to avoid external dependency. Only core functions included.
pragma solidity ^0.8.36;

import "@openzeppelin/contracts/token/ERC721/ERC721.sol";
import {ERC165Checker} from "@openzeppelin/contracts/utils/introspection/ERC165Checker.sol";
import "./IERC3525.sol";
import {IERC3525Metadata} from "./IERC3525Metadata.sol";
import {IERC3525Receiver} from "./IERC3525Receiver.sol";

/// @title ERC3525
/// @notice Semi-fungible token base. Tokens have (id, slot, value).
///         Tokens within the same slot can transfer value between each other.
///         Implements ERC-3525 with its metadata extension and receiver callback.
abstract contract ERC3525 is ERC721, IERC3525, IERC3525Metadata {
    // ── Storage ───────────────────────────────────────────────────────────────

    struct TokenData {
        uint256 id;
        uint256 slot;
        uint256 balance;
    }

    uint256 private _nextTokenId;
    mapping(uint256 => TokenData) private _tokenData;
    // Value allowances are scoped to an approval epoch per token. Any ownership change
    // (transfer, forced transfer, burn) bumps the epoch, so allowances granted by a
    // previous owner become unreachable in O(1) without iterating over operators.
    mapping(uint256 => uint256) private _approvalEpoch;
    mapping(uint256 => mapping(uint256 => mapping(address => uint256))) private _valueApprovals;

    // ── Constructor ───────────────────────────────────────────────────────────

    constructor(string memory name, string memory symbol) ERC721(name, symbol) {
        _nextTokenId = 1;
    }

    // ── Interface support ─────────────────────────────────────────────────────

    function supportsInterface(bytes4 interfaceId)
        public view virtual override(ERC721, IERC165)
        returns (bool)
    {
        return interfaceId == type(IERC3525).interfaceId || interfaceId == type(IERC3525Metadata).interfaceId
            || super.supportsInterface(interfaceId);
    }

    // ── ERC-3525 view ─────────────────────────────────────────────────────────

    function slotOf(uint256 tokenId) public view virtual override returns (uint256) {
        _requireOwned(tokenId);
        return _tokenData[tokenId].slot;
    }

    function balanceOf(uint256 tokenId) public view virtual override returns (uint256) {
        _requireOwned(tokenId);
        return _tokenData[tokenId].balance;
    }

    function allowance(uint256 tokenId, address operator)
        public view virtual override returns (uint256)
    {
        return _valueApprovals[tokenId][_approvalEpoch[tokenId]][operator];
    }

    // ── Approval ──────────────────────────────────────────────────────────────

    function approve(uint256 tokenId, address operator, uint256 value)
        public payable virtual override
    {
        _rejectEther();
        address owner = ownerOf(tokenId);
        require(msg.sender == owner || isApprovedForAll(owner, msg.sender),
                "ERC3525: caller is not owner nor approved-for-all");
        _valueApprovals[tokenId][_approvalEpoch[tokenId]][operator] = value;
        emit ApprovalValue(tokenId, operator, value);
    }

    // ── Value transfer ────────────────────────────────────────────────────────

    function transferFrom(uint256 fromTokenId, uint256 toTokenId, uint256 value)
        public payable virtual override
    {
        _rejectEther();
        _requireSenderApproved(fromTokenId, value);
        require(_tokenData[fromTokenId].slot == _tokenData[toTokenId].slot,
                "ERC3525: tokens in different slots");
        _transferValue(fromTokenId, toTokenId, value);
        _checkOnERC3525Received(fromTokenId, toTokenId, value);
    }

    function transferFrom(uint256 fromTokenId, address to, uint256 value)
        public payable virtual override
        returns (uint256 newTokenId)
    {
        _rejectEther();
        _requireSenderApproved(fromTokenId, value);
        // Create the destination position without issuing value, then move the
        // requested value through the same transfer hook used by token-to-token
        // transfers. Minting with `value` here would credit the destination before
        // `_transferValue` and make it impossible to conserve value with one debit.
        newTokenId = _mintToken(to, _tokenData[fromTokenId].slot, 0);
        _transferValue(fromTokenId, newTokenId, value);
        _checkOnERC3525Received(fromTokenId, newTokenId, value);
        return newTokenId;
    }

    /// @dev Runs after the value has moved (checks-effects-interactions). Only the two public value
    ///      transfers call it: registry-forced operations move value through {_transferValue} directly, so
    ///      a recipient can never veto a court-ordered correction.
    function _checkOnERC3525Received(uint256 fromTokenId, uint256 toTokenId, uint256 value) private {
        address recipient = ownerOf(toTokenId);
        if (recipient.code.length == 0 || !ERC165Checker.supportsInterface(recipient, type(IERC3525Receiver).interfaceId)) {
            return;
        }
        bytes4 response =
            IERC3525Receiver(recipient).onERC3525Received(msg.sender, fromTokenId, toTokenId, value, "");
        require(response == IERC3525Receiver.onERC3525Received.selector, "ERC3525: transfer rejected by receiver");
    }

    /// @dev The ERC-3525 interface declares `approve` / `transferFrom` `payable` (so a sale-style
    ///      implementation may take payment) but this token never does; ether sent along would be
    ///      locked in the contract forever, so it is refused.
    error EtherNotAccepted();

    function _rejectEther() private view {
        if (msg.value != 0) revert EtherNotAccepted();
    }

    // ── Internal helpers ──────────────────────────────────────────────────────

    /// @dev Invalidates all value allowances whenever a token leaves its current owner
    ///      (transfer, forced transfer or burn); allowances are granted by an owner and
    ///      must not survive that owner. No event is emitted for this: like ERC-721, which clears
    ///      its approval silently on `Transfer`, the ownership-changing `Transfer` event itself
    ///      signals that every value allowance of `tokenId` is gone (the operators holding one
    ///      cannot be enumerated, so per-operator zero `ApprovalValue` events are not possible,
    ///      and a synthetic `ApprovalValue(tokenId, address(0), 0)` would be non-standard noise
    ///      that standard indexers would record as a bogus approval). {allowance} is the source
    ///      of truth.
    function _update(address to, uint256 tokenId, address auth)
        internal virtual override returns (address)
    {
        address from = _ownerOf(tokenId);
        if (from != address(0) && from != to) {
            ++_approvalEpoch[tokenId];
        }
        return super._update(to, tokenId, auth);
    }

    function _mintToken(address to, uint256 slot, uint256 value)
        internal virtual returns (uint256 tokenId)
    {
        tokenId = _nextTokenId++;
        // Written before _safeMint so that an onERC721Received callback sees the finished token.
        _tokenData[tokenId] = TokenData({ id: tokenId, slot: slot, balance: value });
        _safeMint(to, tokenId);
        emit TransferValue(0, tokenId, value);
        emit SlotChanged(tokenId, 0, slot);
    }

    function _burnToken(uint256 tokenId) internal virtual {
        require(_tokenData[tokenId].balance == 0, "ERC3525: token has remaining value");
        delete _tokenData[tokenId];
        _burn(tokenId);
    }

    function _transferValue(uint256 fromTokenId, uint256 toTokenId, uint256 value) internal virtual {
        require(_tokenData[fromTokenId].balance >= value, "ERC3525: insufficient balance");
        _tokenData[fromTokenId].balance -= value;
        _tokenData[toTokenId].balance += value;
        emit TransferValue(fromTokenId, toTokenId, value);
    }

    /// @notice Irrevocably destroys `value` from `tokenId`'s balance without crediting any
    ///         other token (a burn sink, mirroring `_mintToken`'s `0 -> tokenId` credit).
    ///         Used by forced-burn (Einziehung) flows where the value must disappear from
    ///         circulation rather than move to another holder.
    function _burnValue(uint256 tokenId, uint256 value) internal virtual {
        require(_tokenData[tokenId].balance >= value, "ERC3525: insufficient balance");
        _tokenData[tokenId].balance -= value;
        emit TransferValue(tokenId, 0, value);
    }

    /// @dev The owner, its approved-for-all operators and the ERC-721 approved address of the token may
    ///      move any of its value (each of them could move the whole token anyway); anyone else spends a
    ///      value allowance.
    function _requireSenderApproved(uint256 tokenId, uint256 value) internal {
        address owner = ownerOf(tokenId);
        if (msg.sender != owner && !isApprovedForAll(owner, msg.sender) && getApproved(tokenId) != msg.sender) {
            uint256 epoch = _approvalEpoch[tokenId];
            require(_valueApprovals[tokenId][epoch][msg.sender] >= value,
                    "ERC3525: insufficient value allowance");
            _valueApprovals[tokenId][epoch][msg.sender] -= value;
        }
    }
}
