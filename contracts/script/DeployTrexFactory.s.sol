// SPDX-License-Identifier: GPL-3.0
pragma solidity ^0.8.36;

import {Script, console} from "forge-std/Script.sol";
import {EwpgTREXFactory} from "../src/factory/EwpgTREXFactory.sol";

/// @notice Deploys {EwpgTREXFactory} (ERC-3643 suites) against an existing T-REX implementation authority and
///         ONCHAINID identity factory. After it, the implementation authority must point at the inner
///         factory (`setTREXFactory(trexFactory)`) and the identity factory must accept it
///         (`addTokenFactory(trexFactory)`); both are calls by their owners, printed below. The wrapper's
///         address is the backend's ERC-3643 factory configuration.
///
///         Required env vars: REGISTRY_WALLET_PRIVATE_KEY, TREX_IMPLEMENTATION_AUTHORITY, ONCHAINID_ID_FACTORY.
///
///         Usage:
///           forge script script/DeployTrexFactory.s.sol --rpc-url $ETH_SEPOLIA_RPC --broadcast
contract DeployTrexFactory is Script {
    function run() external {
        uint256 deployerKey = vm.envUint("REGISTRY_WALLET_PRIVATE_KEY");
        address implementationAuthority = vm.envAddress("TREX_IMPLEMENTATION_AUTHORITY");
        address idFactory = vm.envAddress("ONCHAINID_ID_FACTORY");
        require(implementationAuthority.code.length != 0, "no implementation authority at the given address");
        require(idFactory.code.length != 0, "no identity factory at the given address");

        vm.startBroadcast(deployerKey);
        EwpgTREXFactory factory = new EwpgTREXFactory(implementationAuthority, idFactory);
        vm.stopBroadcast();

        console.log("EwpgTREXFactory       :", address(factory));
        console.log("Inner TREXFactory     :", address(factory.trexFactory()));
        console.log("Next: implementationAuthority.setTREXFactory(inner), idFactory.addTokenFactory(inner)");
    }
}
