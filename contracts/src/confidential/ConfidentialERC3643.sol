// SPDX-License-Identifier: GPL-3.0
pragma solidity ^0.8.36;

import {FHE, euint64, ebool, externalEuint64} from "@fhevm/solidity/lib/FHE.sol";
import {ERC7984} from "@openzeppelin/confidential-contracts/token/ERC7984/ERC7984.sol";
import {ERC7984Freezable} from
    "@openzeppelin/confidential-contracts/token/ERC7984/extensions/ERC7984Freezable.sol";
import {ERC7984Hooked} from "@openzeppelin/confidential-contracts/token/ERC7984/extensions/ERC7984Hooked.sol";
import {ERC7984Restricted} from
    "@openzeppelin/confidential-contracts/token/ERC7984/extensions/ERC7984Restricted.sol";
import {ERC7984Rwa} from "@openzeppelin/confidential-contracts/token/ERC7984/extensions/ERC7984Rwa.sol";
import {IERC7984} from "@openzeppelin/confidential-contracts/interfaces/IERC7984.sol";
import {IERC165} from "@openzeppelin/contracts/utils/introspection/IERC165.sol";
import {IIdentityRegistry} from "@erc3643/registry/interface/IIdentityRegistry.sol";
import {EwpgConfidentialBase} from "./EwpgConfidentialBase.sol";

/**
 * @title ConfidentialERC3643
 * @notice A regulated confidential security token: ERC-7984 with OpenZeppelin's real-world-asset
 *         extension (agents, pause, address blocking, encrypted amount freezes, forced transfers,
 *         address recovery), pluggable ERC-7984 hook modules for transfer rules (for example
 *         ERC7984BalanceCapHookModule), and holder eligibility from an ERC-3643 identity registry.
 *         Identities are public; amounts are encrypted.
 *
 * @dev Eligibility: every recipient (mint, transfer, forced transfer, recovery) must be verified by the
 *      identity registry, and so must the sender of an ordinary transfer.
 *
 * @dev Registry corrections (eWpG). {forceConfidentialTransferFrom}, {recoverAddress} and
 *      {forceConfidentialBurn} execute regardless of a pause, a blocked address, a frozen amount or a
 *      hook module's veto: a court order must not be blocked by the token's own transfer rules. Hook
 *      modules are still told about the movement afterwards so their bookkeeping stays correct. Lifting
 *      a freeze is a separate, explicit step ({unblockUser} / {setConfidentialFrozen}).
 */
contract ConfidentialERC3643 is EwpgConfidentialBase, ERC7984Rwa, ERC7984Hooked {
    IIdentityRegistry public identityRegistry;

    event IdentityRegistryUpdated(address indexed registry);

    error RecipientNotVerified(address recipient);
    error SenderNotVerified(address sender);
    error IdentityRegistryRequired();

    constructor(
        bytes32 _assetId,
        string memory name_,
        string memory symbol_,
        FhevmInfra memory infra,
        address[] memory initialViewers,
        address identityRegistry_,
        address admin
    ) EwpgConfidentialBase(_assetId, name_, symbol_, infra, initialViewers) ERC7984Rwa(admin) {
        _setIdentityRegistry(identityRegistry_);
        _grantRole(AGENT_ROLE, admin);
    }

    function setIdentityRegistry(address identityRegistry_) external onlyAdmin {
        _setIdentityRegistry(identityRegistry_);
    }

    function _setIdentityRegistry(address identityRegistry_) private {
        if (identityRegistry_ == address(0)) revert IdentityRegistryRequired();
        identityRegistry = IIdentityRegistry(identityRegistry_);
        emit IdentityRegistryUpdated(identityRegistry_);
    }

    /// @notice eWpG §26 Einziehung: burns up to the requested amount from `account`, even while the token
    ///         is paused, the address blocked or the amount frozen.
    function forceConfidentialBurn(address account, externalEuint64 encryptedAmount, bytes calldata inputProof)
        external
        onlyAgent
        returns (euint64 burned)
    {
        euint64 amount = FHE.fromExternal(encryptedAmount, inputProof);
        // ERC7984Rwa's pause and restriction checks cannot be overridden for a new selector, so they are
        // lifted for the duration of the burn and restored afterwards.
        bool wasPaused = paused();
        Restriction restriction = getRestriction(account);
        if (wasPaused) _unpause();
        if (restriction == Restriction.BLOCKED) _resetUser(account);
        burned = _burn(account, amount);
        if (restriction == Restriction.BLOCKED) _blockUser(account);
        if (wasPaused) _pause();
        FHE.allow(burned, msg.sender);
    }

    /// @dev Whether the running call is a registry correction. `msg.sig` belongs to the call frame, so a
    ///      hook module re-entering the token during a correction gets none of its exemptions (and a call
    ///      through {multicall} carries the inner selector). ERC7984Rwa recognises only its own forced
    ///      transfer and recovery selectors; the forced burn is added here.
    function _isForced() private pure returns (bool) {
        return _isForceTransfer(msg.sig) || msg.sig == this.forceConfidentialBurn.selector;
    }

    // ── Composition ───────────────────────────────────────────────────────────

    function _update(address from, address to, euint64 amount)
        internal
        override(EwpgConfidentialBase, ERC7984Rwa, ERC7984Hooked)
        returns (euint64)
    {
        if (to != address(0)) {
            if (!identityRegistry.isVerified(to)) revert RecipientNotVerified(to);
            if (from != address(0) && !_isForced() && !identityRegistry.isVerified(from)) {
                revert SenderNotVerified(from);
            }
        }
        return super._update(from, to, amount);
    }

    /// @dev A forced operation is never vetoed by a transfer-rule module.
    function _runPreTransferHooks(address from, address to, euint64 amount)
        internal
        override
        returns (ebool compliant)
    {
        if (_isForced()) return FHE.asEbool(true);
        return super._runPreTransferHooks(from, to, amount);
    }

    /// @dev A forced operation may move frozen tokens; the freeze itself stays on the books.
    function _confidentialAvailable(address account) internal override returns (euint64) {
        return _isForced() ? confidentialBalanceOf(account) : super._confidentialAvailable(account);
    }

    function _authorizeModuleChange() internal view override {
        _checkRole(DEFAULT_ADMIN_ROLE);
    }

    function _requireRegistryAdmin() internal view override {
        _checkRole(DEFAULT_ADMIN_ROLE);
    }

    function decimals() public view override(EwpgConfidentialBase, ERC7984, IERC7984) returns (uint8) {
        return super.decimals();
    }

    function supportsInterface(bytes4 interfaceId)
        public
        view
        override(ERC7984, ERC7984Rwa)
        returns (bool)
    {
        return super.supportsInterface(interfaceId);
    }
}
