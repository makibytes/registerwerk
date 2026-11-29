// SPDX-License-Identifier: GPL-3.0
pragma solidity ^0.8.27;

import "forge-std/Test.sol";
import "@erc3643/ERC-3643/IERC3643.sol";
import "@erc3643/factory/ITREXFactory.sol";
import "@onchain-id/solidity/contracts/interface/IIdentity.sol";

import "../helpers/TrexSuiteDeployer.sol";

uint256 constant TOPIC = 1;

/// @dev The suite's trusted claim issuer: it vouches only for identities it has approved.
contract SelectiveClaimIssuer {
    mapping(address => bool) public approved;

    function approve(address identity) external {
        approved[identity] = true;
    }

    function isClaimValid(address identity, uint256, bytes calldata, bytes calldata) external view returns (bool) {
        return approved[identity];
    }
}

/// @dev Nobody trusts this issuer, and it approves everything.
contract AlwaysValidClaimIssuer {
    function isClaimValid(address, uint256, bytes calldata, bytes calldata) external pure returns (bool) {
        return true;
    }
}

/// @dev Not an ONCHAINID: whatever claim id is asked for, it answers with a claim naming its own issuer.
contract ForgedIdentity {
    address private immutable _issuer;

    constructor(address issuer_) {
        _issuer = issuer_;
    }

    function getClaim(bytes32)
        external
        view
        returns (uint256, uint256, address, bytes memory, bytes memory, string memory)
    {
        return (TOPIC, 1, _issuer, "", "", "");
    }
}

/// @notice ERC-3643 #101: `IdentityRegistry.isVerified` derives each claim id from a trusted issuer,
///         but upstream then asks the issuer named by the identity contract whether the claim is valid.
///         An identity contract that is not an ONCHAINID can therefore name an issuer of its own.
///         `tools/prepare-trex.mjs` patches the generated sources to ask the trusted issuer.
contract EwpgTrexClaimIssuerBindingTest is Test {
    address internal operator = address(0x1);
    address internal investor = address(0xA11CE);
    address internal outsider = address(0xBAD);

    IERC3643 internal token;
    IERC3643IdentityRegistry internal registry;
    SelectiveClaimIssuer internal trustedIssuer;
    TrexDeployment internal trex;

    function setUp() public {
        trex = TrexSuiteDeployer.deploy(operator);
        trustedIssuer = new SelectiveClaimIssuer();

        address[] memory agents = new address[](1);
        agents[0] = operator;
        ITREXFactory.TokenDetails memory details = ITREXFactory.TokenDetails({
            owner: operator,
            name: "Binding Bond",
            symbol: "BIND",
            decimals: 0,
            irs: address(0),
            ONCHAINID: address(0),
            irAgents: agents,
            tokenAgents: agents,
            complianceModules: new address[](0),
            complianceSettings: new bytes[](0)
        });
        uint256[] memory topics = new uint256[](1);
        topics[0] = TOPIC;
        address[] memory issuers = new address[](1);
        issuers[0] = address(trustedIssuer);
        uint256[][] memory issuerClaims = new uint256[][](1);
        issuerClaims[0] = topics;

        vm.prank(operator);
        token = IERC3643(
            trex.factory.deployEwpgSuite(
                keccak256("binding-test"),
                "binding-test",
                details,
                ITREXFactory.ClaimDetails({claimTopics: topics, issuers: issuers, issuerClaims: issuerClaims})
            )
        );
        registry = token.identityRegistry();
    }

    function test_identityCannotNameItsOwnClaimIssuer() public {
        ForgedIdentity forged = new ForgedIdentity(address(new AlwaysValidClaimIssuer()));
        vm.prank(operator);
        registry.registerIdentity(outsider, IIdentity(address(forged)), 276);

        assertFalse(registry.isVerified(outsider), "an issuer the registry does not trust was accepted");
        vm.prank(operator);
        vm.expectRevert();
        token.mint(outsider, 1);
    }

    function test_claimOfTheTrustedIssuerStillVerifies() public {
        vm.prank(operator);
        address identity = trex.idFactory.createIdentity(investor, "investor");
        trustedIssuer.approve(identity);
        vm.prank(investor);
        IIdentity(identity).addClaim(TOPIC, 1, address(trustedIssuer), "", "", "");

        vm.prank(operator);
        registry.registerIdentity(investor, IIdentity(identity), 276);

        assertTrue(registry.isVerified(investor));
        vm.prank(operator);
        token.mint(investor, 1);
        assertEq(token.balanceOf(investor), 1);
    }
}
