// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import "forge-std/Test.sol";
import "@erc3643/ERC-3643/IERC3643.sol";
import "@erc3643/ERC-3643/IERC3643IdentityRegistry.sol";
import "@erc3643/factory/ITREXFactory.sol";
import "@onchain-id/solidity/contracts/Identity.sol";
import {Ownable} from "@openzeppelin/contracts/access/Ownable.sol";
import "../helpers/TrexSuiteDeployer.sol";
import {IIdentity as IClaimSubject} from "../../src/ecosystem/interfaces/IIdentity.sol";
import {EcosystemTrustedIssuersRegistry} from "../../src/ecosystem/EcosystemTrustedIssuersRegistry.sol";
import {OrgRegistry} from "../../src/ecosystem/OrgRegistry.sol";
import {PermissionOracle} from "../../src/ecosystem/PermissionOracle.sol";
import {PermissionRegistry} from "../../src/ecosystem/PermissionRegistry.sol";
import {RegistryClaimIssuer} from "../../src/ecosystem/RegistryClaimIssuer.sol";

/// @notice {RegistryClaimIssuer} where claims are consumed: the real ONCHAINID `Identity`, a real
///         T-REX suite and the ecosystem `PermissionOracle`.
contract RegistryClaimIssuerTest is Test {
    uint256 constant TOPIC_KYC = 1;
    uint256 constant TOPIC_AML = 2;

    address registry = address(0xA11CE); // token owner/agent and identity management key
    address authority = address(0x4337); // stands for the RegistryAccount that owns the issuer
    address wallet = address(0x1234);

    RegistryClaimIssuer issuer;
    IERC3643 token;
    IERC3643IdentityRegistry identityRegistry;
    Identity identity;

    function setUp() public {
        issuer = new RegistryClaimIssuer(authority);

        TrexDeployment memory trex = TrexSuiteDeployer.deploy(registry);
        address[] memory agents = new address[](1);
        agents[0] = registry;
        uint256[] memory topics = new uint256[](2);
        topics[0] = TOPIC_KYC;
        topics[1] = TOPIC_AML;
        address[] memory issuers = new address[](1);
        issuers[0] = address(issuer);
        uint256[][] memory issuerClaims = new uint256[][](1);
        issuerClaims[0] = topics;
        vm.prank(registry);
        token = IERC3643(
            trex.factory
                .deployEwpgSuite(
                    keccak256("p7"),
                    "registerwerk-p7",
                    ITREXFactory.TokenDetails({
                        owner: registry,
                        name: "P7",
                        symbol: "P7",
                        decimals: 0,
                        irs: address(0),
                        ONCHAINID: address(0),
                        irAgents: agents,
                        tokenAgents: agents,
                        complianceModules: new address[](0),
                        complianceSettings: new bytes[](0)
                    }),
                    ITREXFactory.ClaimDetails({claimTopics: topics, issuers: issuers, issuerClaims: issuerClaims})
                )
        );
        identityRegistry = token.identityRegistry();

        identity = new Identity(registry, false);
        vm.prank(registry);
        identityRegistry.registerIdentity(wallet, IIdentity(address(identity)), 276);
    }

    function _data(uint256 topic) internal view returns (bytes memory) {
        return abi.encode(topic, issuer.CLAIM_SCHEME(), address(issuer), uint256(0), "");
    }

    /// Issuer records, then the identity's claim key stores the claim (with no signature bytes).
    function _issue(uint256 topic) internal {
        bytes memory data = _data(topic);
        uint256 scheme = issuer.CLAIM_SCHEME();
        vm.prank(authority);
        issuer.registerClaim(address(identity), topic, data);
        vm.prank(registry);
        identity.addClaim(topic, scheme, address(issuer), "", data, "");
    }

    function test_recordedClaims_verifyTheInvestor_andRevocationEndsIt() public {
        assertFalse(identityRegistry.isVerified(wallet));
        _issue(TOPIC_KYC);
        assertFalse(identityRegistry.isVerified(wallet), "AML still missing");
        _issue(TOPIC_AML);
        assertTrue(identityRegistry.isVerified(wallet));

        bytes memory kyc = _data(TOPIC_KYC);
        vm.prank(authority);
        issuer.revokeClaim(address(identity), TOPIC_KYC, kyc);
        assertFalse(identityRegistry.isVerified(wallet));
    }

    function test_unrecordedClaim_cannotBeAddedToAnIdentity() public {
        bytes memory data = _data(TOPIC_KYC);
        uint256 scheme = issuer.CLAIM_SCHEME();
        vm.prank(registry);
        vm.expectRevert();
        identity.addClaim(TOPIC_KYC, scheme, address(issuer), "", data, "");
    }

    /// A record is for one identity, one topic and one data blob.
    function test_recordDoesNotCarryOver() public {
        _issue(TOPIC_KYC);
        bytes memory data = _data(TOPIC_KYC);
        IClaimSubject subject = IClaimSubject(address(identity));
        assertTrue(issuer.isClaimValid(subject, TOPIC_KYC, "", data));
        assertFalse(issuer.isClaimValid(IClaimSubject(address(0xBEEF)), TOPIC_KYC, "", data));
        assertFalse(issuer.isClaimValid(subject, TOPIC_AML, "", data));
        assertFalse(issuer.isClaimValid(subject, TOPIC_KYC, "", _data(TOPIC_AML)));
    }

    function test_onlyTheOwnerIssuesAndRevokes_andRevocationIsFinal() public {
        bytes memory data = _data(TOPIC_KYC);
        vm.expectRevert(abi.encodeWithSelector(Ownable.OwnableUnauthorizedAccount.selector, address(this)));
        issuer.registerClaim(address(identity), TOPIC_KYC, data);
        vm.expectRevert(abi.encodeWithSelector(Ownable.OwnableUnauthorizedAccount.selector, address(this)));
        issuer.revokeClaim(address(identity), TOPIC_KYC, data);

        bytes32 hash = issuer.claimHash(address(identity), TOPIC_KYC, data);
        vm.startPrank(authority);
        vm.expectRevert(abi.encodeWithSelector(RegistryClaimIssuer.ClaimNotValid.selector, hash));
        issuer.revokeClaim(address(identity), TOPIC_KYC, data);

        issuer.registerClaim(address(identity), TOPIC_KYC, data);
        vm.expectRevert(abi.encodeWithSelector(RegistryClaimIssuer.ClaimAlreadyRecorded.selector, hash));
        issuer.registerClaim(address(identity), TOPIC_KYC, data);

        issuer.revokeClaim(address(identity), TOPIC_KYC, data);
        vm.expectRevert(abi.encodeWithSelector(RegistryClaimIssuer.ClaimAlreadyRecorded.selector, hash));
        issuer.registerClaim(address(identity), TOPIC_KYC, data);
        assertEq(uint8(issuer.statusOf(address(identity), TOPIC_KYC, data)), 2);
        vm.stopPrank();
    }

    function test_permissionOracle_countsARecordedClaimOfATrustedIssuer() public {
        OrgRegistry orgs = new OrgRegistry(address(this));
        PermissionRegistry permissions = new PermissionRegistry(address(this), orgs);
        EcosystemTrustedIssuersRegistry tir = new EcosystemTrustedIssuersRegistry(address(this));
        PermissionOracle oracle = new PermissionOracle(address(this), orgs, permissions, tir);
        uint256[] memory topics = new uint256[](1);
        topics[0] = TOPIC_KYC;
        tir.addTrustedIssuer(address(issuer), topics);
        orgs.registerOrg(address(identity), 276);
        orgs.addMember(address(identity), wallet, new bytes32[](0), "");

        assertFalse(oracle.hasClaimTopic(wallet, TOPIC_KYC));
        _issue(TOPIC_KYC);
        assertTrue(oracle.hasClaimTopic(wallet, TOPIC_KYC));
    }
}
