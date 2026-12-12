// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Script.sol";
import {IEntryPoint} from "@openzeppelin/contracts/interfaces/IERC4337.sol";
import {ERC4337Utils} from "@openzeppelin/contracts/account/utils/ERC4337Utils.sol";
import {RegistryAccount} from "../src/accounts/RegistryAccount.sol";
import {SlhDsaSha2128sVerifier} from "../src/crypto/SlhDsaSha2128sVerifier.sol";
import {RegistryClaimIssuer} from "../src/ecosystem/RegistryClaimIssuer.sol";

/// @notice Deploys a hybrid `RegistryAccount` (ECDSA + SLH-DSA-SHA2-128s, both required) and the
///         `RegistryClaimIssuer` it owns. The deploying key pays the gas and gets no authority.
///
///         Env:
///         - `REGISTRY_WALLET_PRIVATE_KEY` — deployer.
///         - `REGISTRY_ACCOUNT_ECDSA_SIGNER` — address of the ECDSA signer.
///         - `REGISTRY_ACCOUNT_PQ_PUBLIC_KEY` — 32 bytes, SLH-DSA-SHA2-128s `PK.seed ‖ PK.root`.
///         - `SLH_DSA_VERIFIER` — optional, an already deployed verifier (one per chain suffices).
///         - `REGISTRY_ACCOUNT_RECOVERY_PQ_PUBLIC_KEY` — 32 bytes, the SLH-DSA-SHA2-128s key that may
///           replace both signers after a delay. Keep its private key offline, apart from the signers.
///           Without it, losing a signer's key locks the account and its roles for good.
///         - `REGISTRY_ACCOUNT_RECOVERY_DELAY` — optional, seconds, default 7 days (1 to 180 days).
///         - `ENTRY_POINT` — optional, defaults to the canonical EntryPoint v0.9. The registry backend
///           does not use it (`executeSigned`); it only has to exist for UserOperations.
///
///         Afterwards: set the chain's `SLH_DSA_VERIFIER_*` configuration to the verifier, attach the
///         account in the operator API (that runs its first signed execution), then move the registry's
///         roles to it with `HandOverToRegistryAccount.s.sol`.
contract DeployRegistryAccount is Script {
    function run() external returns (RegistryAccount account, RegistryClaimIssuer issuer) {
        uint256 deployerKey = vm.envUint("REGISTRY_WALLET_PRIVATE_KEY");
        address ecdsaSigner = vm.envAddress("REGISTRY_ACCOUNT_ECDSA_SIGNER");
        bytes32 pqPublicKey = vm.envBytes32("REGISTRY_ACCOUNT_PQ_PUBLIC_KEY");
        address verifier = vm.envOr("SLH_DSA_VERIFIER", address(0));
        address entryPoint = vm.envOr("ENTRY_POINT", address(ERC4337Utils.ENTRYPOINT_V09));
        bytes32 recoveryPublicKey = vm.envOr("REGISTRY_ACCOUNT_RECOVERY_PQ_PUBLIC_KEY", bytes32(0));
        uint32 recoveryDelay = uint32(vm.envOr("REGISTRY_ACCOUNT_RECOVERY_DELAY", uint256(7 days)));
        require(ecdsaSigner != address(0) && pqPublicKey != bytes32(0), "both signers are required");
        require(entryPoint != address(0), "ENTRY_POINT must not be zero");
        if (entryPoint.code.length == 0) {
            console.log("No EntryPoint at", entryPoint, "- UserOperations will not work on this chain.");
        }

        vm.startBroadcast(deployerKey);
        if (verifier == address(0)) verifier = address(new SlhDsaSha2128sVerifier());
        bytes[] memory signers = new bytes[](2);
        signers[0] = abi.encodePacked(ecdsaSigner);
        signers[1] = abi.encodePacked(verifier, pqPublicKey);
        bytes memory recoveryKey;
        if (recoveryPublicKey != bytes32(0)) recoveryKey = abi.encodePacked(verifier, recoveryPublicKey);
        account = new RegistryAccount(
            IEntryPoint(entryPoint), signers, recoveryKey, recoveryKey.length == 0 ? 0 : recoveryDelay
        );
        issuer = new RegistryClaimIssuer(address(account));
        vm.stopBroadcast();

        console.log("SlhDsaSha2128sVerifier :", verifier);
        console.log("RegistryAccount        :", address(account));
        console.log("RegistryClaimIssuer    :", address(issuer));
        if (recoveryPublicKey == bytes32(0)) {
            console.log("WARNING: no recovery key. Losing a signer's key locks this account for good.");
        } else {
            console.log("Recovery delay (s)     :", recoveryDelay);
        }
        console.log("Next: attach the account in the operator API, then HandOverToRegistryAccount.s.sol.");
        console.log("Trust the claim issuer for its topics (ecosystem and T-REX trusted-issuer registries).");
    }
}
