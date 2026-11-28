// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import {Script, console} from "forge-std/Script.sol";
import {ZamaConfig} from "@fhevm/solidity/config/ZamaConfig.sol";
import {CoprocessorConfig} from "@fhevm/solidity/lib/Impl.sol";
import {EwpgConfidentialBase} from "../src/confidential/EwpgConfidentialBase.sol";
import {EwpgConfidentialFactory} from "../src/factory/EwpgConfidentialFactory.sol";

/// @notice Deploys {EwpgConfidentialFactory} with the FHEVM host-contract addresses of the target chain,
///         taken from Zama's `ZamaConfig` (Ethereum, Polygon, their testnets and the local fhEVM network; any
///         other chain reverts). Its address is the backend's `registerwerk.contracts.confidential-factory.*`.
///
///         The factory embeds both confidential token creation codes, so its own deployment costs about
///         61M gas under EIP-8037 (state gas; see docs/platform/glamsterdam.md).
///
///         Reads REGISTRY_WALLET_PRIVATE_KEY from the environment.
///
///         Usage:
///           forge script script/DeployConfidentialFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast
contract DeployConfidentialFactory is Script {
    function run() external {
        uint256 deployerKey = vm.envUint("REGISTRY_WALLET_PRIVATE_KEY");
        address registryWallet = vm.addr(deployerKey);
        CoprocessorConfig memory zama = ZamaConfig.getCoprocessorConfig();

        vm.startBroadcast(deployerKey);
        EwpgConfidentialFactory factory = new EwpgConfidentialFactory(
            EwpgConfidentialBase.FhevmInfra({
                aclAddress: zama.ACLAddress,
                coprocessorAddress: zama.CoprocessorAddress,
                kmsVerifierAddress: zama.KMSVerifierAddress
            }),
            registryWallet
        );
        vm.stopBroadcast();

        console.log("EwpgConfidentialFactory :", address(factory));
        console.log("Registry wallet         :", registryWallet);
    }
}
