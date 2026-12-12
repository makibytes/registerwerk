// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Script.sol";
import {RegistryAccount} from "../src/accounts/RegistryAccount.sol";

/// @notice Moves what one key holds on a list of contracts to a `RegistryAccount`. For each contract
///         it looks at what the key actually has there:
///         - `AccessControl` admin / operator role — granted to the account;
///         - T-REX agent — the account is added (needs the key to own the contract);
///         - `EwpgCompliance` registry — `transferRegistry`, the account then calls `acceptRegistry`;
///         - ownership — `transferOwnership`; a two-step owner then calls `acceptOwnership`.
///
///         The old key keeps its roles and agent entries unless `RENOUNCE=true`. Ownership of a
///         one-step `Ownable` contract is gone for the old key at once, which is why the script
///         refuses an account that has not executed a single operation: it could not be undone.
///
///         Env: `REGISTRY_WALLET_PRIVATE_KEY` (current holder), `REGISTRY_ACCOUNT`,
///         `HANDOVER_CONTRACTS` (comma-separated addresses), `RENOUNCE` (optional, default false).
///
///         Not covered: `AssetTokenFactory.registryWallet` is immutable (deploy a new factory for the
///         account), and ONCHAINID management keys on identities (`addKey` per identity).
contract HandOverToRegistryAccount is Script {
    bytes32 private constant ADMIN_ROLE = 0x00; // AccessControl.DEFAULT_ADMIN_ROLE
    bytes32 private constant OPERATOR_ROLE = keccak256("OPERATOR_ROLE");

    error AccountCannotBeProven(string reason);
    error NothingHeld(address target);

    function run() external {
        handOver(
            vm.envUint("REGISTRY_WALLET_PRIVATE_KEY"),
            vm.envAddress("REGISTRY_ACCOUNT"),
            vm.envAddress("HANDOVER_CONTRACTS", ","),
            vm.envOr("RENOUNCE", false)
        );
    }

    function handOver(uint256 key, address account, address[] memory targets, bool renounce) public {
        _requireProven(account);
        address holder = vm.addr(key);
        vm.startBroadcast(key);
        for (uint256 i = 0; i < targets.length; i++) {
            _handOver(targets[i], holder, account, renounce);
        }
        vm.stopBroadcast();
    }

    /// @dev The account records a signed execution it ran, and only the account can advance its EntryPoint
    ///      nonce; either shows that all its signers have signed something the chain accepted.
    function _requireProven(address account) private view {
        if (account.code.length == 0) revert AccountCannotBeProven("no contract at REGISTRY_ACCOUNT");
        RegistryAccount registryAccount = RegistryAccount(payable(account));
        if (registryAccount.getSignerCount() < registryAccount.MIN_SIGNERS()) {
            revert AccountCannotBeProven("not a RegistryAccount with two or more signers");
        }
        bool operated = registryAccount.hasRunSignedExecution()
            || (address(registryAccount.entryPoint()).code.length > 0 && registryAccount.getNonce() > 0);
        if (!operated) {
            revert AccountCannotBeProven("attach it in the operator API (or send one operation from it) first");
        }
        (bytes memory recoveryKey,,) = registryAccount.recovery();
        if (recoveryKey.length == 0) {
            console.log("WARNING: the account has no recovery key. Losing a signer's key loses these roles.");
        }
    }

    function _handOver(address target, address holder, address account, bool renounce) private {
        bool admin = _isTrue(target, abi.encodeWithSignature("hasRole(bytes32,address)", ADMIN_ROLE, holder));
        bool operator = _isTrue(target, abi.encodeWithSignature("hasRole(bytes32,address)", OPERATOR_ROLE, holder));
        bool agent = _isTrue(target, abi.encodeWithSignature("isAgent(address)", holder));
        bool registry = _addressOf(target, "registry()") == holder;
        bool owner = _addressOf(target, "owner()") == holder;
        if (!(admin || operator || agent || registry || owner)) revert NothingHeld(target);
        console.log("Contract", target);

        if (operator) _call(target, abi.encodeWithSignature("grantRole(bytes32,address)", OPERATOR_ROLE, account));
        if (admin) _call(target, abi.encodeWithSignature("grantRole(bytes32,address)", ADMIN_ROLE, account));
        if (agent && owner) {
            _call(target, abi.encodeWithSignature("addAgent(address)", account));
            if (renounce) _call(target, abi.encodeWithSignature("removeAgent(address)", holder));
        } else if (agent) {
            console.log("  the key is an agent but not the owner: have the owner add the account as agent");
        }
        if (registry) {
            _call(target, abi.encodeWithSignature("transferRegistry(address)", account));
            console.log("  account must call acceptRegistry()");
        }
        if (owner) {
            _call(target, abi.encodeWithSignature("transferOwnership(address)", account));
            if (_addressOf(target, "pendingOwner()") == account) console.log("  account must call acceptOwnership()");
        }
        if (renounce) {
            if (operator) {
                _call(target, abi.encodeWithSignature("renounceRole(bytes32,address)", OPERATOR_ROLE, holder));
            }
            if (admin) _call(target, abi.encodeWithSignature("renounceRole(bytes32,address)", ADMIN_ROLE, holder));
        }
    }

    function _call(address target, bytes memory data) private {
        (bool ok, bytes memory returned) = target.call(data);
        if (!ok) {
            assembly ("memory-safe") {
                revert(add(returned, 32), mload(returned))
            }
        }
    }

    function _isTrue(address target, bytes memory data) private view returns (bool) {
        (bool ok, bytes memory returned) = target.staticcall(data);
        return ok && returned.length == 32 && abi.decode(returned, (uint256)) == 1;
    }

    function _addressOf(address target, string memory signature) private view returns (address) {
        (bool ok, bytes memory returned) = target.staticcall(abi.encodeWithSignature(signature));
        return ok && returned.length == 32 ? abi.decode(returned, (address)) : address(0);
    }
}
