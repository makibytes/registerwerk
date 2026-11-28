// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import {EwpgConfidentialBase} from "../../src/confidential/EwpgConfidentialBase.sol";
import {FHE, ebool, euint64, externalEuint64} from "@fhevm/solidity/lib/FHE.sol";
import {CoprocessorConfig} from "@fhevm/solidity/lib/Impl.sol";
import {ERC7984Restricted} from
    "@openzeppelin/confidential-contracts/token/ERC7984/extensions/ERC7984Restricted.sol";
import {IERC7984} from "@openzeppelin/confidential-contracts/interfaces/IERC7984.sol";
import {IERC7984HookModule} from "@openzeppelin/confidential-contracts/interfaces/IERC7984HookModule.sol";
import {IERC7984Rwa} from "@openzeppelin/confidential-contracts/interfaces/IERC7984Rwa.sol";
import {IERC165} from "@openzeppelin/contracts/interfaces/IERC165.sol";
import {Pausable} from "@openzeppelin/contracts/utils/Pausable.sol";
import "../helpers/FhevmMockSetup.sol";
import "../../src/confidential/ConfidentialERC3643.sol";

/// @dev A T-REX identity registry reduced to what the token asks: who is verified.
contract MockIdentityRegistry {
    mapping(address => bool) public isVerified;

    function setVerified(address who, bool verified) external {
        isVerified[who] = verified;
    }
}

/// @dev An ERC-7984 hook module that approves or vetoes every transfer and counts the post-transfer calls.
contract MockHookModule is IERC7984HookModule {
    bool public allow = true;
    uint256 public postCalls;
    address public lastFrom;
    address public lastTo;

    constructor(EwpgConfidentialBase.FhevmInfra memory infra) {
        FHE.setCoprocessor(CoprocessorConfig(infra.aclAddress, infra.coprocessorAddress, infra.kmsVerifierAddress));
    }

    function setAllow(bool allowed) external {
        allow = allowed;
    }

    function preTransfer(address, address, euint64) external returns (ebool result) {
        result = FHE.asEbool(allow);
        FHE.allowTransient(result, msg.sender);
    }

    function postTransfer(address from, address to, euint64) external {
        ++postCalls;
        lastFrom = from;
        lastTo = to;
    }

    function onInstall(bytes calldata) external {}

    function supportsInterface(bytes4 id) external pure returns (bool) {
        return id == type(IERC7984HookModule).interfaceId || id == type(IERC165).interfaceId;
    }
}

/// @notice Tests for the confidential ERC-3643 security token on the cleartext FHEVM mocks (see
///         test/mocks/MockFhevm.sol): identity eligibility, agent controls, hook modules and the registry's
///         forced corrections.
contract ConfidentialERC3643Test is FhevmMockSetup {
    ConfidentialERC3643 token;
    MockIdentityRegistry identity;
    MockHookModule module;
    EwpgConfidentialBase.FhevmInfra infra;

    address owner = makeAddr("owner");
    address alice = makeAddr("alice");
    address bob = makeAddr("bob");
    address spender = makeAddr("spender");
    address agent = makeAddr("agent");
    address stranger = makeAddr("stranger");
    address operatorViewer = makeAddr("operatorViewer");
    address auditorViewer = makeAddr("auditorViewer");
    bytes32 assetId = keccak256("conf-erc3643");

    function setUp() public {
        infra = _deployFhevmMocks();
        identity = new MockIdentityRegistry();
        module = new MockHookModule(infra);
        identity.setVerified(alice, true);
        identity.setVerified(bob, true);

        address[] memory viewers = new address[](2);
        viewers[0] = operatorViewer;
        viewers[1] = auditorViewer;
        token = new ConfidentialERC3643(
            assetId, "Confidential Security Token", "cSEC", infra, viewers, address(identity), owner
        );
    }

    function _mint(address to, uint256 amount) internal {
        (externalEuint64 handle, bytes memory proof) = _input(amount);
        vm.prank(owner);
        token.confidentialMint(to, handle, proof);
    }

    function _balance(address who) internal view returns (uint256) {
        return _clear(token.confidentialBalanceOf(who));
    }

    function _transfer(address from, address to, uint256 amount) internal returns (euint64) {
        (externalEuint64 handle, bytes memory proof) = _input(amount);
        vm.prank(from);
        return token.confidentialTransfer(to, handle, proof);
    }

    function _installModule() internal {
        vm.prank(owner);
        token.installModule(address(module), "");
    }

    // ── Metadata and roles ─────────────────────────────────────────────────

    function test_metadataRolesAndInterfaces() public view {
        assertEq(token.assetId(), assetId);
        assertEq(token.name(), "Confidential Security Token");
        assertEq(token.symbol(), "cSEC");
        assertEq(token.decimals(), 0);
        assertEq(address(token.identityRegistry()), address(identity));
        assertFalse(token.paused());
        assertTrue(token.isAdmin(owner));
        assertTrue(token.isAgent(owner));
        assertTrue(token.supportsInterface(type(IERC7984).interfaceId));
        assertTrue(token.supportsInterface(type(IERC7984Rwa).interfaceId));
    }

    function test_constructorRequiresAnIdentityRegistry() public {
        address[] memory none = new address[](0);
        vm.expectRevert(ConfidentialERC3643.IdentityRegistryRequired.selector);
        new ConfidentialERC3643(assetId, "x", "X", infra, none, address(0), owner);
    }

    function test_agentsAreManagedByTheAdmin() public {
        vm.prank(owner);
        token.addAgent(agent);
        vm.prank(agent);
        token.pause();
        assertTrue(token.paused());
        vm.prank(owner);
        token.removeAgent(agent);
        assertFalse(token.isAgent(agent));
        vm.prank(agent);
        vm.expectRevert();
        token.unpause();
    }

    function test_agentAndAdminFunctionsRefuseOutsiders() public {
        (externalEuint64 handle, bytes memory proof) = _input(1);
        vm.startPrank(stranger);
        vm.expectRevert();
        token.confidentialMint(alice, handle, proof);
        vm.expectRevert();
        token.confidentialBurn(alice, handle, proof);
        vm.expectRevert();
        token.forceConfidentialBurn(alice, handle, proof);
        vm.expectRevert();
        token.forceConfidentialTransferFrom(alice, bob, handle, proof);
        vm.expectRevert();
        token.pause();
        vm.expectRevert();
        token.blockUser(alice);
        vm.expectRevert();
        token.setIdentityRegistry(address(identity));
        vm.expectRevert();
        token.installModule(address(module), "");
        vm.expectRevert();
        token.addViewer(stranger);
        vm.expectRevert();
        token.requestSupplyDisclosure();
        vm.stopPrank();
    }

    // ── Eligibility ────────────────────────────────────────────────────────

    function test_mintToAVerifiedInvestor() public {
        _mint(alice, 1_000);
        assertEq(_balance(alice), 1_000);
        assertEq(_clear(token.confidentialTotalSupply()), 1_000);
        assertTrue(_persistAllowed(token.confidentialBalanceOf(alice), alice));
        assertTrue(_persistAllowed(token.confidentialBalanceOf(alice), operatorViewer));
    }

    function test_mintRefusesAnUnverifiedRecipient() public {
        (externalEuint64 handle, bytes memory proof) = _input(1);
        vm.prank(owner);
        vm.expectRevert(abi.encodeWithSelector(ConfidentialERC3643.RecipientNotVerified.selector, stranger));
        token.confidentialMint(stranger, handle, proof);
    }

    function test_transferRequiresBothPartiesVerified() public {
        _mint(alice, 10);
        _transfer(alice, bob, 4);
        assertEq(_balance(bob), 4);

        identity.setVerified(bob, false);
        (externalEuint64 handle, bytes memory proof) = _input(1);
        vm.prank(alice);
        vm.expectRevert(abi.encodeWithSelector(ConfidentialERC3643.RecipientNotVerified.selector, bob));
        token.confidentialTransfer(bob, handle, proof);
        identity.setVerified(bob, true);
        identity.setVerified(alice, false);
        vm.prank(alice);
        vm.expectRevert(abi.encodeWithSelector(ConfidentialERC3643.SenderNotVerified.selector, alice));
        token.confidentialTransfer(bob, handle, proof);
    }

    /// An operator-initiated transfer is subject to the same rules as a direct one.
    function test_operatorTransferIsGatedLikeADirectOne() public {
        _mint(alice, 100);
        vm.prank(alice);
        token.setOperator(spender, uint48(block.timestamp + 1 days));
        (externalEuint64 handle, bytes memory proof) = _input(1);

        vm.prank(owner);
        token.pause();
        vm.prank(spender);
        vm.expectRevert(Pausable.EnforcedPause.selector);
        token.confidentialTransferFrom(alice, bob, handle, proof);
        vm.prank(owner);
        token.unpause();

        vm.prank(owner);
        token.blockUser(alice);
        vm.prank(spender);
        vm.expectRevert(abi.encodeWithSelector(ERC7984Restricted.UserRestricted.selector, alice));
        token.confidentialTransferFrom(alice, bob, handle, proof);
        vm.prank(owner);
        token.unblockUser(alice);

        identity.setVerified(bob, false);
        vm.prank(spender);
        vm.expectRevert(abi.encodeWithSelector(ConfidentialERC3643.RecipientNotVerified.selector, bob));
        token.confidentialTransferFrom(alice, bob, handle, proof);
    }

    function test_blockedAddressCannotReceiveOrBurn() public {
        _mint(alice, 10);
        vm.prank(owner);
        token.blockUser(bob);
        (externalEuint64 handle, bytes memory proof) = _input(1);
        vm.prank(alice);
        vm.expectRevert(abi.encodeWithSelector(ERC7984Restricted.UserRestricted.selector, bob));
        token.confidentialTransfer(bob, handle, proof);

        vm.prank(owner);
        token.blockUser(alice);
        vm.prank(owner);
        vm.expectRevert(abi.encodeWithSelector(ERC7984Restricted.UserRestricted.selector, alice));
        token.confidentialBurn(alice, handle, proof);
    }

    // ── Hook modules ───────────────────────────────────────────────────────

    /// A module veto is silent (ERC-7984): the transfer moves zero.
    function test_hookModuleCanVetoAndIsToldAfterwards() public {
        _mint(alice, 100);
        _installModule();
        _transfer(alice, bob, 10);
        assertEq(_balance(bob), 10);
        assertEq(module.postCalls(), 1);

        module.setAllow(false);
        euint64 moved = _transfer(alice, bob, 10);
        assertEq(_clear(moved), 0);
        assertEq(_balance(bob), 10);
    }

    // ── Forced corrections (eWpG) ──────────────────────────────────────────

    /// Pause, block, amount freeze and a vetoing module must not stop a court-ordered transfer; the module
    /// is still told so its bookkeeping stays right.
    function test_forcedTransferBypassesEveryTokenRestriction() public {
        _mint(alice, 500);
        _installModule();
        module.setAllow(false);
        (externalEuint64 frozen, bytes memory frozenProof) = _input(500);
        vm.startPrank(owner);
        token.setConfidentialFrozen(alice, frozen, frozenProof);
        token.blockUser(alice);
        token.pause();
        (externalEuint64 handle, bytes memory proof) = _input(200);
        token.forceConfidentialTransferFrom(alice, bob, handle, proof);
        vm.stopPrank();

        assertEq(_balance(alice), 300);
        assertEq(_balance(bob), 200);
        assertEq(module.postCalls(), 1, "told about the forced transfer");
        assertTrue(token.paused(), "the pause stays");
        assertFalse(token.canTransact(alice), "the block stays");
    }

    function test_forcedTransferStillNeedsAVerifiedRecipient() public {
        _mint(alice, 5);
        identity.setVerified(bob, false);
        (externalEuint64 handle, bytes memory proof) = _input(1);
        vm.prank(owner);
        vm.expectRevert(abi.encodeWithSelector(ConfidentialERC3643.RecipientNotVerified.selector, bob));
        token.forceConfidentialTransferFrom(alice, bob, handle, proof);
    }

    function test_forcedBurnBypassesPauseBlockFreezeAndRestoresThem() public {
        _mint(alice, 100);
        _installModule();
        module.setAllow(false);
        (externalEuint64 frozen, bytes memory frozenProof) = _input(100);
        vm.startPrank(owner);
        token.setConfidentialFrozen(alice, frozen, frozenProof);
        token.blockUser(alice);
        token.pause();
        (externalEuint64 handle, bytes memory proof) = _input(60);
        euint64 burned = token.forceConfidentialBurn(alice, handle, proof);
        vm.stopPrank();

        assertEq(_clear(burned), 60);
        assertEq(_balance(alice), 40);
        assertEq(_clear(token.confidentialTotalSupply()), 40);
        assertTrue(token.paused(), "restored");
        assertFalse(token.canTransact(alice), "restored");
    }

    /// Nothing of a forced burn's exemptions carries over to the following calls.
    function test_forcedBurnExemptionsEndWithTheCall() public {
        _mint(alice, 100);
        _installModule();
        (externalEuint64 handle, bytes memory proof) = _input(10);
        vm.prank(owner);
        token.forceConfidentialBurn(alice, handle, proof);
        module.setAllow(false);
        assertEq(_clear(_transfer(alice, bob, 10)), 0, "ordinary transfers are vetoed again");
    }

    function test_recoverAddressMovesTheBalanceToAVerifiedWallet() public {
        _mint(alice, 70);
        vm.prank(owner);
        token.blockUser(alice);
        vm.prank(owner);
        token.recoverAddress(alice, bob);
        assertEq(_balance(bob), 70);
        assertEq(_balance(alice), 0);
        assertFalse(token.canTransact(bob), "the restriction follows the holder");
    }

    /// A forced burn through multicall carries its own selector, so it is exempt there too.
    function test_forcedBurnWorksThroughMulticallWhilePaused() public {
        _mint(alice, 10);
        vm.prank(owner);
        token.pause();
        (externalEuint64 handle, bytes memory proof) = _input(10);
        bytes[] memory calls = new bytes[](1);
        calls[0] = abi.encodeCall(token.forceConfidentialBurn, (alice, handle, proof));
        vm.prank(owner);
        token.multicall(calls);
        assertEq(_balance(alice), 0);
    }

    // ── Viewers ────────────────────────────────────────────────────────────

    function test_viewersAreAdminManagedAndIdempotent() public {
        assertEq(token.viewers().length, 2);
        address issuerWallet = makeAddr("issuerWallet");
        vm.startPrank(owner);
        token.addViewer(issuerWallet);
        token.addViewer(operatorViewer);
        assertEq(token.viewers().length, 3);
        token.removeViewer(operatorViewer);
        token.removeViewer(stranger);
        vm.stopPrank();
        assertEq(token.viewers().length, 2);
        assertTrue(token.isViewer(issuerWallet));
        assertFalse(token.isViewer(operatorViewer));
    }
}
