// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import {FHE, euint64, externalEuint64} from "@fhevm/solidity/lib/FHE.sol";
import {ERC7984} from "@openzeppelin/confidential-contracts/token/ERC7984/ERC7984.sol";
import {ERC7984Freezable} from
    "@openzeppelin/confidential-contracts/token/ERC7984/extensions/ERC7984Freezable.sol";
import {Ownable} from "@openzeppelin/contracts/access/Ownable.sol";
import {Ownable2Step} from "@openzeppelin/contracts/access/Ownable2Step.sol";
import {EwpgConfidentialBase} from "./EwpgConfidentialBase.sol";

/**
 * @title ConfidentialERC20
 * @notice An ERC-7984 confidential fungible token (OpenZeppelin Confidential Contracts on Zama's fhEVM):
 *         balances and transfer amounts are `euint64` ciphertexts. Delegated transfers use ERC-7984
 *         operators (`setOperator`). The registry (owner) mints, burns and may freeze an encrypted
 *         amount of a holder's balance; {EwpgConfidentialBase} adds the registry's viewer access and the
 *         verified supply disclosure.
 */
contract ConfidentialERC20 is EwpgConfidentialBase, ERC7984Freezable, Ownable2Step {
    constructor(
        bytes32 _assetId,
        string memory name_,
        string memory symbol_,
        FhevmInfra memory infra,
        address[] memory initialViewers,
        address owner_
    ) EwpgConfidentialBase(_assetId, name_, symbol_, infra, initialViewers) Ownable(owner_) {}

    function confidentialMint(address to, externalEuint64 encryptedAmount, bytes calldata inputProof)
        external
        onlyOwner
        returns (euint64 minted)
    {
        minted = _mint(to, FHE.fromExternal(encryptedAmount, inputProof));
        FHE.allow(minted, msg.sender);
    }

    /// @notice Burns up to the requested amount (0 if the unfrozen balance is smaller: the ERC-7984
    ///         silent-failure rule). The returned and emitted handle says what was burned.
    function confidentialBurn(address from, externalEuint64 encryptedAmount, bytes calldata inputProof)
        external
        onlyOwner
        returns (euint64 burned)
    {
        burned = _burn(from, FHE.fromExternal(encryptedAmount, inputProof));
        FHE.allow(burned, msg.sender);
    }

    /// @notice Freezes `encryptedAmount` of `account`'s balance (it replaces any earlier frozen amount;
    ///         encrypt 0 to lift the freeze).
    function setConfidentialFrozen(address account, externalEuint64 encryptedAmount, bytes calldata inputProof)
        external
        onlyOwner
    {
        _setConfidentialFrozen(account, FHE.fromExternal(encryptedAmount, inputProof));
    }

    function _update(address from, address to, euint64 amount)
        internal
        override(EwpgConfidentialBase, ERC7984Freezable)
        returns (euint64)
    {
        return super._update(from, to, amount);
    }

    function decimals() public view override(EwpgConfidentialBase, ERC7984) returns (uint8) {
        return super.decimals();
    }

    function _requireRegistryAdmin() internal view override {
        _checkOwner();
    }
}
