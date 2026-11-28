// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Test.sol";
import "../src/tokens/EwpgERC3525.sol";
import {IERC3525} from "../src/standards/erc3525/IERC3525.sol";
import {IERC3525Metadata} from "../src/standards/erc3525/IERC3525Metadata.sol";
import {IERC3525Receiver} from "../src/standards/erc3525/IERC3525Receiver.sol";
import {IERC165} from "@openzeppelin/contracts/utils/introspection/IERC165.sol";
import {IERC721Receiver} from "@openzeppelin/contracts/token/ERC721/IERC721Receiver.sol";
import "../src/factory/AssetTokenFactory.sol";
import "../src/factory/AssetTokenFactoryBootstrap.sol";

/// @dev Holds ERC-721 tokens; optionally declares IERC3525Receiver and answers with `response`.
contract Erc3525Holder is IERC165, IERC721Receiver, IERC3525Receiver {
    bool public immutable declaresReceiver;
    bytes4 public response = IERC3525Receiver.onERC3525Received.selector;
    uint256 public calls;
    uint256 public lastValue;
    uint256 public slotSeenOnMint;

    constructor(bool declaresReceiver_) {
        declaresReceiver = declaresReceiver_;
    }

    function setResponse(bytes4 response_) external {
        response = response_;
    }

    function supportsInterface(bytes4 id) external view returns (bool) {
        return id == type(IERC165).interfaceId || (declaresReceiver && id == type(IERC3525Receiver).interfaceId);
    }

    function onERC721Received(address, address, uint256 tokenId, bytes calldata) external returns (bytes4) {
        slotSeenOnMint = EwpgERC3525(msg.sender).slotOf(tokenId);
        return IERC721Receiver.onERC721Received.selector;
    }

    function onERC3525Received(address, uint256, uint256, uint256 value, bytes calldata) external returns (bytes4) {
        calls++;
        lastValue = value;
        return response;
    }
}

contract EwpgERC3525Test is Test {
    EwpgERC3525 token;
    AssetTokenFactory factory;

    address registry = makeAddr("registry");
    address alice = makeAddr("alice");
    address bob = makeAddr("bob");
    address mallory = makeAddr("mallory");

    bytes32 constant ASSET_ID = keccak256("test-asset-uuid");
    uint256 constant SLOT_BONDS = 1;

    function setUp() public {
        vm.startPrank(registry);
        token = new EwpgERC3525("Registerwerk Bond A", "RWBA", registry, ASSET_ID);
        token.whitelist(alice);
        token.whitelist(bob);
        vm.stopPrank();
    }

    // ── Minting ───────────────────────────────────────────────────────────────

    function test_mint_createsTokenWithCorrectSlotAndValue() public {
        vm.prank(registry);
        uint256 tokenId = token.mint(alice, SLOT_BONDS, 1000e18);
        assertEq(token.slotOf(tokenId), SLOT_BONDS);
        assertEq(token.balanceOf(tokenId), 1000e18);
        assertEq(token.ownerOf(tokenId), alice);
    }

    function test_mint_revertsForNonWhitelistedRecipient() public {
        vm.prank(registry);
        vm.expectRevert("EwpgERC3525: recipient not whitelisted");
        token.mint(mallory, SLOT_BONDS, 100e18);
    }

    function test_mint_respectsSlotSupplyCap() public {
        vm.startPrank(registry);
        token.setSlotSupplyCap(SLOT_BONDS, 500e18);
        vm.expectRevert("EwpgERC3525: slot supply cap exceeded");
        token.mint(alice, SLOT_BONDS, 501e18);
        vm.stopPrank();
    }

    function test_mint_revertsOnPausedSlot() public {
        vm.startPrank(registry);
        token.pauseSlot(SLOT_BONDS);
        vm.expectRevert("EwpgERC3525: slot is paused");
        token.mint(alice, SLOT_BONDS, 100e18);
        vm.stopPrank();
    }

    // ── Value transfer compliance ──────────────────────────────────────────────

    function test_transferValue_blockedWhenSlotPaused() public {
        vm.startPrank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        uint256 tokenB = token.mint(bob, SLOT_BONDS, 0);
        token.pauseSlot(SLOT_BONDS);
        vm.stopPrank();

        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: slot is paused");
        token.transferFrom(tokenA, tokenB, 100e18);
    }

    function test_transferValue_blockedWhenSourceTokenFrozen() public {
        vm.startPrank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        uint256 tokenB = token.mint(bob, SLOT_BONDS, 0);
        token.freezeToken(tokenA, "AML check");
        vm.stopPrank();

        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: source token is frozen");
        token.transferFrom(tokenA, tokenB, 100e18);
    }

    function test_transferValue_allowedAfterUnfreeze() public {
        vm.startPrank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        uint256 tokenB = token.mint(bob, SLOT_BONDS, 0);
        token.freezeToken(tokenA, "AML");
        token.unfreezeToken(tokenA);
        vm.stopPrank();

        vm.prank(alice);
        token.approve(tokenA, alice, 200e18);
        vm.prank(alice);
        token.transferFrom(tokenA, tokenB, 200e18);
        assertEq(token.balanceOf(tokenB), 200e18);
    }

    function test_transferValueToAddress_conservesValueExactlyOnce() public {
        vm.prank(registry);
        uint256 sourceTokenId = token.mint(alice, SLOT_BONDS, 1000e18);

        vm.prank(alice);
        uint256 destinationTokenId = token.transferFrom(sourceTokenId, bob, 400e18);

        assertEq(token.ownerOf(destinationTokenId), bob);
        assertEq(token.slotOf(destinationTokenId), SLOT_BONDS);
        assertEq(token.balanceOf(sourceTokenId), 600e18);
        assertEq(token.balanceOf(destinationTokenId), 400e18);
        assertEq(token.balanceOf(sourceTokenId) + token.balanceOf(destinationTokenId), 1000e18);
    }

    function test_transferValueToAddress_canMoveFullBalance() public {
        vm.prank(registry);
        uint256 sourceTokenId = token.mint(alice, SLOT_BONDS, 1000e18);

        vm.prank(alice);
        uint256 destinationTokenId = token.transferFrom(sourceTokenId, bob, 1000e18);

        assertEq(token.balanceOf(sourceTokenId), 0);
        assertEq(token.balanceOf(destinationTokenId), 1000e18);
    }

    function test_transferValueToAddress_revertsAtomicallyForUnwhitelistedDestination() public {
        vm.prank(registry);
        uint256 sourceTokenId = token.mint(alice, SLOT_BONDS, 1000e18);

        vm.prank(registry);
        token.removeFromWhitelist(bob);

        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: recipient not whitelisted");
        token.transferFrom(sourceTokenId, bob, 400e18);

        assertEq(token.ownerOf(sourceTokenId), alice);
        assertEq(token.balanceOf(sourceTokenId), 1000e18);
        vm.expectRevert();
        token.ownerOf(sourceTokenId + 1);

        // The failed destination mint must not consume a token ID or leave an orphan.
        vm.startPrank(registry);
        token.whitelist(bob);
        uint256 nextTokenId = token.mint(bob, SLOT_BONDS, 0);
        vm.stopPrank();
        assertEq(nextTokenId, sourceTokenId + 1);
    }

    // ── Whole-token ownership transfer compliance ─────────────────────────────

    function test_wholeTransferFrom_succeedsAndConservesPosition() public {
        uint256 tokenId = _mintWholeToken();

        vm.prank(alice);
        token.transferFrom(alice, bob, tokenId);

        _assertWholePosition(tokenId, bob);
    }

    function test_safeWholeTransferFrom_succeedsAndConservesPosition() public {
        uint256 tokenId = _mintWholeToken();

        vm.prank(alice);
        token.safeTransferFrom(alice, bob, tokenId);

        _assertWholePosition(tokenId, bob);
    }

    function test_wholeTransferFrom_revertsWhenGloballyPaused() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.pause();

        _expectWholeTransferRevert(tokenId, false, "EwpgCompliance: transfers are paused");
    }

    function test_safeWholeTransferFrom_revertsWhenGloballyPaused() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.pause();

        _expectWholeTransferRevert(tokenId, true, "EwpgCompliance: transfers are paused");
    }

    function test_wholeTransferFrom_revertsWhenSourceAddressFrozen() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.freezeAddress(alice, "sanctions hold");

        _expectWholeTransferRevert(tokenId, false, "EwpgCompliance: sender is frozen");
    }

    function test_safeWholeTransferFrom_revertsWhenSourceAddressFrozen() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.freezeAddress(alice, "sanctions hold");

        _expectWholeTransferRevert(tokenId, true, "EwpgCompliance: sender is frozen");
    }

    function test_wholeTransferFrom_revertsWhenDestinationAddressFrozen() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.freezeAddress(bob, "sanctions hold");

        _expectWholeTransferRevert(tokenId, false, "EwpgCompliance: recipient is frozen");
    }

    function test_safeWholeTransferFrom_revertsWhenDestinationAddressFrozen() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.freezeAddress(bob, "sanctions hold");

        _expectWholeTransferRevert(tokenId, true, "EwpgCompliance: recipient is frozen");
    }

    function test_wholeTransferFrom_revertsWhenTokenFrozen() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.freezeToken(tokenId, "sanctions hold");

        _expectWholeTransferRevert(tokenId, false, "EwpgERC3525: token is frozen");
    }

    function test_safeWholeTransferFrom_revertsWhenTokenFrozen() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.freezeToken(tokenId, "sanctions hold");

        _expectWholeTransferRevert(tokenId, true, "EwpgERC3525: token is frozen");
    }

    function test_wholeTransferFrom_revertsWhenSlotPaused() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.pauseSlot(SLOT_BONDS);

        _expectWholeTransferRevert(tokenId, false, "EwpgERC3525: slot is paused");
    }

    function test_safeWholeTransferFrom_revertsWhenSlotPaused() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.pauseSlot(SLOT_BONDS);

        _expectWholeTransferRevert(tokenId, true, "EwpgERC3525: slot is paused");
    }

    function test_wholeTransferFrom_revertsWhenDestinationNotWhitelisted() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.removeFromWhitelist(bob);

        _expectWholeTransferRevert(tokenId, false, "EwpgERC3525: recipient not whitelisted");
    }

    function test_safeWholeTransferFrom_revertsWhenDestinationNotWhitelisted() public {
        uint256 tokenId = _mintWholeToken();
        vm.prank(registry);
        token.removeFromWhitelist(bob);

        _expectWholeTransferRevert(tokenId, true, "EwpgERC3525: recipient not whitelisted");
    }

    // ── Forced operations ─────────────────────────────────────────────────────

    function test_forcedTransferValue_bypassesCompliance() public {
        vm.startPrank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        uint256 tokenB = token.mint(bob, SLOT_BONDS, 0);
        token.pauseSlot(SLOT_BONDS);
        token.forcedTransferValue(tokenA, tokenB, 500e18, unicode"BaFin §24");
        vm.stopPrank();
        assertEq(token.balanceOf(tokenA), 500e18);
        assertEq(token.balanceOf(tokenB), 500e18);
    }

    /// The interface makes `approve`/`transferFrom` payable, but the token never takes payment: ether
    /// sent along would be locked forever (slither `locked-ether`), so it is refused.
    function test_payableEntryPoints_rejectEther() public {
        vm.startPrank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        uint256 tokenB = token.mint(bob, SLOT_BONDS, 0);
        vm.stopPrank();
        vm.deal(alice, 1 ether);

        vm.startPrank(alice);
        vm.expectRevert(ERC3525.EtherNotAccepted.selector);
        token.approve{value: 1 wei}(tokenA, bob, 1e18);
        vm.expectRevert(ERC3525.EtherNotAccepted.selector);
        token.transferFrom{value: 1 wei}(tokenA, tokenB, 1e18);
        vm.expectRevert(ERC3525.EtherNotAccepted.selector);
        token.transferFrom{value: 1 wei}(tokenA, bob, 1e18);
        vm.stopPrank();

        assertEq(address(token).balance, 0);
        vm.prank(alice);
        token.transferFrom(tokenA, tokenB, 1e18); // zero value still works
        assertEq(token.balanceOf(tokenB), 1e18);
    }

    /// The force-operation flag is transient (EIP-1153): a forced operation must not leave a
    /// storage slot behind, and the flag must be cleared again so the compliance hooks bite afterwards.
    function test_forceOpFlag_isTransientAndClearedAfterwards() public {
        vm.prank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        vm.prank(registry);
        uint256 tokenB = token.mint(bob, SLOT_BONDS, 0);

        vm.record();
        vm.prank(registry);
        token.forcedTransferValue(tokenA, tokenB, 10e18, "BaFin Az. 1");
        (, bytes32[] memory writes) = vm.accesses(address(token));
        // balances of the two tokens are the only persistent writes (the flag would add a third slot)
        uint256 distinct;
        for (uint256 i; i < writes.length; ++i) {
            bool seen;
            for (uint256 j; j < i; ++j) {
                if (writes[j] == writes[i]) seen = true;
            }
            if (!seen) ++distinct;
        }
        assertEq(distinct, 2, "a forced value transfer writes the two token balances only");

        // Flag cleared: an ordinary transfer to a non-whitelisted address is blocked again.
        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: recipient not whitelisted");
        token.transferFrom(tokenA, mallory, 1e18);
    }

    function test_forcedTransferValue_revertsForDifferentSlots() public {
        vm.startPrank(registry);
        uint256 tokenA = token.mint(alice, SLOT_BONDS, 1000e18);
        uint256 tokenB = token.mint(bob, 2, 0);
        vm.expectRevert("EwpgERC3525: tokens in different slots");
        token.forcedTransferValue(tokenA, tokenB, 100e18, "err");
        vm.stopPrank();
    }

    /// @notice Regression test for the §26 Einziehung no-op bug: forceBurnValue used to
    ///         emit ForcedValueBurn without ever reducing the token's balance. Assert the
    ///         balance actually drops by exactly `value`, not just that the event fired.
    function test_forceBurnValue_reducesBalance() public {
        vm.startPrank(registry);
        uint256 tokenId = token.mint(alice, SLOT_BONDS, 1000e18);

        vm.expectEmit(true, false, false, true, address(token));
        emit EwpgERC3525.ForcedValueBurn(tokenId, 400e18, unicode"BaFin Einziehungsverfügung");
        token.forceBurnValue(tokenId, 400e18, unicode"BaFin Einziehungsverfügung");
        vm.stopPrank();

        assertEq(token.balanceOf(tokenId), 600e18);
    }

    function test_forceBurnValue_revertsOnInsufficientBalance() public {
        vm.startPrank(registry);
        uint256 tokenId = token.mint(alice, SLOT_BONDS, 100e18);
        vm.expectRevert("EwpgERC3525: insufficient balance");
        token.forceBurnValue(tokenId, 200e18, "err");
        vm.stopPrank();
    }

    function test_forceBurnValue_bypassesPauseAndFreeze() public {
        vm.startPrank(registry);
        uint256 tokenId = token.mint(alice, SLOT_BONDS, 1000e18);
        token.pauseSlot(SLOT_BONDS);
        token.freezeToken(tokenId, "sanctions hold");
        token.forceBurnValue(tokenId, 300e18, unicode"BaFin Einziehungsverfügung");
        vm.stopPrank();

        assertEq(token.balanceOf(tokenId), 700e18);
    }

    function test_forcedWholeTransfer_bypassesAllOwnershipGuardsAndConservesPosition() public {
        uint256 tokenId = _mintWholeToken();

        vm.startPrank(registry);
        token.pauseSlot(SLOT_BONDS);
        token.freezeToken(tokenId, "sanctions hold");
        token.freezeAddress(alice, "source hold");
        token.freezeAddress(mallory, "destination hold");
        token.pause();
        token.forcedTransfer(alice, mallory, tokenId, unicode"BaFin §24");
        vm.stopPrank();

        _assertWholePosition(tokenId, mallory);

        // A subsequent normal move still sees the controls: the force bypass is call-scoped.
        vm.prank(mallory);
        vm.expectRevert("EwpgCompliance: transfers are paused");
        token.transferFrom(mallory, bob, tokenId);
    }

    function test_forcedWholeBurn_bypassesPauseAndFreeze() public {
        uint256 tokenId = _mintWholeToken();

        vm.startPrank(registry);
        token.pauseSlot(SLOT_BONDS);
        token.freezeToken(tokenId, "sanctions hold");
        token.freezeAddress(alice, "source hold");
        token.pause();
        token.forceBurn(alice, tokenId, unicode"BaFin §26");
        vm.stopPrank();

        vm.expectRevert();
        token.ownerOf(tokenId);
        vm.expectRevert();
        token.balanceOf(tokenId);
    }

    // ── Value allowances across ownership changes (T1-01) ───────────────────

    function test_valueAllowance_clearedByForcedTransfer() public {
        address thief2 = makeAddr("thief2");
        vm.startPrank(registry);
        token.whitelist(thief2);
        token.whitelist(mallory);
        uint256 id = token.mint(mallory, SLOT_BONDS, 1_000_000e6);
        vm.stopPrank();
        vm.prank(mallory);
        token.approve(id, thief2, type(uint256).max);

        vm.startPrank(registry);
        vm.recordLogs();
        token.forcedTransfer(mallory, alice, id, unicode"court order §24");
        // The ownership change resets every value allowance silently (as ERC-721 does); no
        // synthetic ApprovalValue event may be emitted.
        Vm.Log[] memory logs = vm.getRecordedLogs();
        bytes32 approvalValueTopic = IERC3525.ApprovalValue.selector;
        for (uint256 i = 0; i < logs.length; i++) {
            assertTrue(logs[i].topics[0] != approvalValueTopic, "unexpected ApprovalValue on ownership change");
        }
        token.freezeAddress(mallory, "fraud");
        vm.stopPrank();

        assertEq(token.ownerOf(id), alice);
        assertEq(token.allowance(id, thief2), 0);
        vm.prank(thief2);
        vm.expectRevert("ERC3525: insufficient value allowance");
        token.transferFrom(id, thief2, 1_000_000e6);
        assertEq(token.balanceOf(id), 1_000_000e6);
    }

    function test_valueAllowance_clearedBySale() public {
        uint256 id = _mintWholeToken();
        vm.prank(alice);
        token.approve(id, mallory, 1000e18);
        vm.prank(alice);
        token.transferFrom(alice, bob, id);

        assertEq(token.allowance(id, mallory), 0);
        vm.prank(mallory);
        vm.expectRevert("ERC3525: insufficient value allowance");
        token.transferFrom(id, bob, 1000e18);
    }

    function test_valueAllowance_grantedByNewOwnerWorks() public {
        uint256 id = _mintWholeToken();
        vm.prank(alice);
        token.approve(id, bob, 1000e18);
        vm.prank(alice);
        token.transferFrom(alice, bob, id);

        // New owner grants a fresh allowance under the new epoch.
        address delegate = makeAddr("delegate");
        vm.prank(registry);
        token.whitelist(delegate);
        vm.prank(bob);
        token.approve(id, delegate, 400e18);
        assertEq(token.allowance(id, delegate), 400e18);
        vm.prank(delegate);
        uint256 newId = token.transferFrom(id, delegate, 400e18);
        assertEq(token.balanceOf(newId), 400e18);
        assertEq(token.allowance(id, delegate), 0);
    }

    /// Parity with Cairo `compliant_value_move`: an allowance granted before the operator was
    /// frozen must not stay spendable between two non-frozen parties.
    function test_valueAllowance_notSpendableByFrozenOperator() public {
        uint256 id = _mintWholeToken();
        vm.prank(registry);
        uint256 bobId = token.mint(bob, SLOT_BONDS, 1);
        vm.prank(alice);
        token.approve(id, mallory, 300);
        vm.prank(registry);
        token.freezeAddress(mallory, "sanctions");

        vm.prank(mallory);
        vm.expectRevert("EwpgERC3525: caller address is frozen");
        token.transferFrom(id, bobId, 100);
        vm.prank(mallory);
        vm.expectRevert("EwpgERC3525: caller address is frozen");
        token.transferFrom(id, bob, 100);
        assertEq(token.allowance(id, mallory), 300);

        vm.prank(registry);
        token.unfreezeAddress(mallory);
        vm.prank(mallory);
        token.transferFrom(id, bobId, 100);
        assertEq(token.balanceOf(bobId), 101);
        assertEq(token.allowance(id, mallory), 200);
    }

    function test_approve_revertsWhileTokenFrozen() public {
        uint256 id = _mintWholeToken();
        vm.prank(registry);
        token.freezeToken(id, "stolen key");
        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: token is frozen");
        token.approve(id, bob, 100);
        assertEq(token.allowance(id, bob), 0);
    }

    function test_approve_revertsWhileOwnerFrozen() public {
        uint256 id = _mintWholeToken();
        vm.prank(registry);
        token.freezeAddress(alice, "stolen key");
        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: owner address is frozen");
        token.approve(id, bob, 100);
    }

    function test_approve_revertsForFrozenOperatorOrPaused() public {
        uint256 id = _mintWholeToken();
        vm.prank(registry);
        token.freezeAddress(bob, "sanctions");
        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: operator address is frozen");
        token.approve(id, bob, 100);

        vm.prank(registry);
        token.pauseSlot(SLOT_BONDS);
        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: slot is paused");
        token.approve(id, mallory, 100);

        vm.startPrank(registry);
        token.unpauseSlot(SLOT_BONDS);
        token.pause();
        vm.stopPrank();
        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: global transfers are paused");
        token.approve(id, mallory, 100);
    }

    // ── H15: a holder can always revoke a delegate, however restricted the position is ──────────

    function _approvedOperator() private returns (uint256 id) {
        id = _mintWholeToken();
        vm.prank(alice);
        token.approve(id, mallory, 300);
        assertEq(token.allowance(id, mallory), 300);
    }

    /// @notice H15 (red-first): `approve(…, 0)` used to revert under every restriction `approve(…, n)`
    ///         does — so the holder of a position frozen *because* an operator key was compromised
    ///         could not revoke that operator, whose allowance would be spendable again on unfreeze.
    function test_approveZero_revokesWhileTokenFrozen() public {
        uint256 id = _approvedOperator();
        vm.prank(registry);
        token.freezeToken(id, "stolen operator key");
        vm.prank(alice);
        try token.approve(id, mallory, 0) {} catch {}
        assertEq(token.allowance(id, mallory), 0, "holder could not revoke a delegate of a frozen token");
    }

    function test_approveZero_revokesWhileOwnerFrozen() public {
        uint256 id = _approvedOperator();
        vm.prank(registry);
        token.freezeAddress(alice, "stolen key");
        vm.prank(alice);
        try token.approve(id, mallory, 0) {} catch {}
        assertEq(token.allowance(id, mallory), 0, "a frozen holder could not revoke a delegate");
    }

    function test_approveZero_revokesWhileSlotOrGloballyPaused() public {
        uint256 id = _approvedOperator();
        vm.prank(registry);
        uint256 id2 = token.mint(alice, SLOT_BONDS, 500);
        vm.prank(alice);
        token.approve(id2, mallory, 50);

        vm.prank(registry);
        token.pauseSlot(SLOT_BONDS);
        vm.prank(alice);
        try token.approve(id, mallory, 0) {} catch {}
        assertEq(token.allowance(id, mallory), 0, "holder could not revoke a delegate while the slot is paused");

        vm.startPrank(registry);
        token.unpauseSlot(SLOT_BONDS);
        token.pause();
        vm.stopPrank();
        vm.prank(alice);
        try token.approve(id2, mallory, 0) {} catch {}
        assertEq(token.allowance(id2, mallory), 0, "holder could not revoke a delegate while transfers are paused");
    }

    function test_approveZero_revokesForAFrozenOperator() public {
        uint256 id = _approvedOperator();
        vm.prank(registry);
        token.freezeAddress(mallory, "sanctions");
        vm.prank(alice);
        try token.approve(id, mallory, 0) {} catch {}
        assertEq(token.allowance(id, mallory), 0, "holder could not revoke a frozen operator");
    }

    /// @notice Only the holder (or its approved-for-all operator) may revoke, and a non-zero value is
    ///         still refused under every restriction.
    function test_approveZero_stillRequiresTheHolderAndNonZeroStaysRestricted() public {
        uint256 id = _approvedOperator();
        vm.prank(registry);
        token.freezeToken(id, "stolen operator key");

        vm.prank(bob);
        vm.expectRevert("ERC3525: caller is not owner nor approved-for-all");
        token.approve(id, mallory, 0);

        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: token is frozen");
        token.approve(id, mallory, 1);

        vm.prank(alice);
        token.approve(id, mallory, 0);
        assertEq(token.allowance(id, mallory), 0);
    }

    // ── Token-to-token recipient whitelist (T1-02) ──────────────────────────

    function test_transferValueToToken_revertsForDewhitelistedRecipient() public {
        vm.startPrank(registry);
        uint256 a = token.mint(alice, SLOT_BONDS, 500e6);
        uint256 b = token.mint(bob, SLOT_BONDS, 1);
        token.removeFromWhitelist(bob);
        vm.stopPrank();

        vm.prank(alice);
        vm.expectRevert("EwpgERC3525: recipient not whitelisted");
        token.transferFrom(a, b, 500e6);
        assertEq(token.balanceOf(b), 1);

        // A registry correction still reaches the position.
        vm.prank(registry);
        token.forcedTransferValue(a, b, 500e6, unicode"BaFin §24");
        assertEq(token.balanceOf(b), 500e6 + 1);
    }

    // ── Slot metadata ─────────────────────────────────────────────────────────

    function test_setSlotMetadataHash_emitsEvent() public {
        bytes32 hash = keccak256("coupon=0.05,maturity=2030-12-01");
        vm.prank(registry);
        vm.expectEmit(true, false, false, true);
        emit EwpgERC3525.SlotMetadataHashSet(SLOT_BONDS, hash);
        token.setSlotMetadataHash(SLOT_BONDS, hash);
    }

    // ── Access control ────────────────────────────────────────────────────────

    function test_adminFunctions_revertForNonRegistry() public {
        vm.startPrank(mallory);
        vm.expectRevert();
        token.pauseSlot(SLOT_BONDS);
        vm.expectRevert();
        token.freezeToken(1, "hack");
        vm.stopPrank();
    }

    // ── Factory dispatch ──────────────────────────────────────────────────────

    function test_factory_deploysErc3525ViaTokenType3() public {
        factory = new AssetTokenFactory(registry);
        vm.startPrank(registry);
        AssetTokenFactoryBootstrap.configure(factory, registry);
        vm.stopPrank();
        vm.prank(registry);
        address tokenAddr = factory.deployToken(3, "Bond", "BND", ASSET_ID);
        assertFalse(tokenAddr == address(0));
        EwpgERC3525 deployed = EwpgERC3525(tokenAddr);
        assertEq(deployed.assetId(), ASSET_ID);
    }

    function _mintWholeToken() private returns (uint256 tokenId) {
        vm.prank(registry);
        tokenId = token.mint(alice, SLOT_BONDS, 1000e18);
    }

    function _expectWholeTransferRevert(uint256 tokenId, bool safe, bytes memory reason) private {
        vm.prank(alice);
        vm.expectRevert(reason);
        if (safe) {
            token.safeTransferFrom(alice, bob, tokenId);
        } else {
            token.transferFrom(alice, bob, tokenId);
        }
        _assertWholePosition(tokenId, alice);
    }

    function _assertWholePosition(uint256 tokenId, address expectedOwner) private view {
        assertEq(token.ownerOf(tokenId), expectedOwner);
        assertEq(token.slotOf(tokenId), SLOT_BONDS);
        assertEq(token.balanceOf(tokenId), 1000e18);
    }

    // ── EIP-3525 conformance ──────────────────────────────────────────────────

    function test_interfaceIds_matchTheEip() public view {
        assertEq(type(IERC3525).interfaceId, bytes4(0xd5358140));
        assertEq(type(IERC3525Receiver).interfaceId, bytes4(0x009ce20b));
        assertEq(type(IERC3525Metadata).interfaceId, bytes4(0xe1600902));
        assertTrue(token.supportsInterface(0xd5358140));
        assertTrue(token.supportsInterface(0xe1600902));
        assertTrue(token.supportsInterface(0x80ac58cd)); // ERC-721
        assertTrue(token.supportsInterface(0x5b5e139f)); // ERC-721 metadata
        assertFalse(token.supportsInterface(0xffffffff));
    }

    function test_valueDecimals_isZeroBecauseTheRegisterCountsWholeUnits() public view {
        assertEq(token.valueDecimals(), 0);
    }

    function test_metadataUris_areRegistryControlled() public {
        vm.prank(alice);
        vm.expectRevert();
        token.setContractURI("ipfs://nope");

        vm.startPrank(registry);
        token.setContractURI("ipfs://contract");
        token.setSlotURI(SLOT_BONDS, "ipfs://slot-1");
        vm.stopPrank();
        assertEq(token.contractURI(), "ipfs://contract");
        assertEq(token.slotURI(SLOT_BONDS), "ipfs://slot-1");
        assertEq(token.slotURI(2), "");
    }

    function _holderWithPosition(bool declaresReceiver) private returns (Erc3525Holder holder, uint256 from, uint256 to) {
        holder = new Erc3525Holder(declaresReceiver);
        vm.startPrank(registry);
        token.whitelist(address(holder));
        from = token.mint(alice, SLOT_BONDS, 100);
        to = token.mint(address(holder), SLOT_BONDS, 0);
        vm.stopPrank();
    }

    function test_receiver_isToldAboutIncomingValue() public {
        (Erc3525Holder holder, uint256 from, uint256 to) = _holderWithPosition(true);
        vm.prank(alice);
        token.transferFrom(from, to, 40);
        assertEq(holder.calls(), 1);
        assertEq(holder.lastValue(), 40);
    }

    function test_receiver_canRefuseIncomingValue() public {
        (Erc3525Holder holder, uint256 from, uint256 to) = _holderWithPosition(true);
        holder.setResponse(0xdeadbeef);
        vm.prank(alice);
        vm.expectRevert("ERC3525: transfer rejected by receiver");
        token.transferFrom(from, to, 40);
        assertEq(token.balanceOf(from), 100);
    }

    function test_receiver_cannotVetoARegistryForcedTransfer() public {
        (Erc3525Holder holder, uint256 from, uint256 to) = _holderWithPosition(true);
        holder.setResponse(0xdeadbeef);
        vm.prank(registry);
        token.forcedTransferValue(from, to, 40, "court order");
        assertEq(token.balanceOf(to), 40);
        assertEq(holder.calls(), 0);
    }

    function test_contractWithoutReceiverInterface_isNotCalled() public {
        (Erc3525Holder holder, uint256 from, uint256 to) = _holderWithPosition(false);
        vm.prank(alice);
        token.transferFrom(from, to, 40);
        assertEq(holder.calls(), 0);
        assertEq(token.balanceOf(to), 40);
    }

    function test_transferToAddress_receiverSeesTheSlotWhileTheTokenIsMinted() public {
        (Erc3525Holder holder, uint256 from,) = _holderWithPosition(true);
        vm.prank(alice);
        token.transferFrom(from, address(holder), 25);
        assertEq(holder.slotSeenOnMint(), SLOT_BONDS);
        assertEq(holder.lastValue(), 25);
    }

    function test_erc721ApprovedAddress_canMoveValue() public {
        vm.startPrank(registry);
        uint256 from = token.mint(alice, SLOT_BONDS, 100);
        uint256 to = token.mint(bob, SLOT_BONDS, 0);
        vm.stopPrank();
        vm.prank(alice);
        token.approve(bob, from);
        vm.prank(bob);
        token.transferFrom(from, to, 10);
        assertEq(token.balanceOf(to), 10);
    }

    function test_slotCap_countsOutstandingValueSoDestroyedValueFreesRoom() public {
        vm.startPrank(registry);
        token.setSlotSupplyCap(SLOT_BONDS, 100);
        uint256 a = token.mint(alice, SLOT_BONDS, 100);
        vm.expectRevert("EwpgERC3525: slot supply cap exceeded");
        token.mint(bob, SLOT_BONDS, 1);

        token.forceBurnValue(a, 30, "Einziehung");
        token.mint(bob, SLOT_BONDS, 30);
        token.burn(a, "redeemed");
        (, uint256 outstanding,,) = token.slotConfig(SLOT_BONDS);
        assertEq(outstanding, 30);
        token.mint(bob, SLOT_BONDS, 70);
        vm.stopPrank();
    }

    function test_forceBurnOfAWholeToken_freesItsSlotValue() public {
        vm.startPrank(registry);
        uint256 a = token.mint(alice, SLOT_BONDS, 50);
        token.forceBurn(alice, a, "Einziehung");
        vm.stopPrank();
        (, uint256 outstanding,,) = token.slotConfig(SLOT_BONDS);
        assertEq(outstanding, 0);
    }
}
