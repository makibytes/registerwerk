// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import {IClaimIssuer} from "../../../src/ecosystem/interfaces/IClaimIssuer.sol";
import {IIdentity} from "../../../src/ecosystem/interfaces/IIdentity.sol";

/// @notice The part of an ONCHAINID that matters to the backend's claim issuance: only its manager adds a claim,
///         and the claim's issuer has to call it valid at that moment. The backend integration test deploys it
///         (`RegistrySmartAccountIT`); the Solidity tests use the real ONCHAINID.
contract MockClaimSubject {
    address public immutable manager;
    mapping(uint256 claimTopic => address issuer) public claimIssuer;

    constructor(address manager_) {
        manager = manager_;
    }

    function addClaim(
        uint256 claimTopic,
        uint256,
        address issuer,
        bytes calldata signature,
        bytes calldata data,
        string calldata
    ) external {
        require(msg.sender == manager, "not the manager");
        require(
            IClaimIssuer(issuer).isClaimValid(IIdentity(address(this)), claimTopic, signature, data), "invalid claim"
        );
        claimIssuer[claimTopic] = issuer;
    }
}
