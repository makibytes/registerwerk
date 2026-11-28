// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Test.sol";
import "../src/tokens/EwpgERC7540.sol";
import "../src/interfaces/IERC7540.sol";
import "../src/factory/AssetTokenFactory.sol";
import "../src/factory/AssetTokenFactoryBootstrap.sol";
import "@openzeppelin/contracts/token/ERC20/ERC20.sol";

/// @dev Minimal USDC mock.
contract MockUSDC7540 is ERC20 {
    constructor() ERC20("USD Coin", "USDC") {
        _mint(msg.sender, 10_000_000e6);
    }

    function decimals() public pure override returns (uint8) {
        return 6;
    }
}

/// @dev USDC-like token that burns 1% of every transfer (the "fee-on-transfer" class).
contract FeeOnTransferToken7540 is ERC20 {
    constructor() ERC20("Fee Token", "FEE") {
        _mint(msg.sender, 10_000_000e6);
    }

    function decimals() public pure override returns (uint8) {
        return 6;
    }

    function _update(address from, address to, uint256 value) internal override {
        if (from != address(0) && to != address(0)) {
            uint256 fee = value / 100;
            super._update(from, address(0), fee);
            value -= fee;
        }
        super._update(from, to, value);
    }
}

contract EwpgERC7540Test is Test {
    EwpgERC7540 vault;
    MockUSDC7540 usdc;
    AssetTokenFactory factory;

    address registry = makeAddr("registry");
    address alice = makeAddr("alice");
    address bob = makeAddr("bob");

    bytes32 constant ASSET_ID = keccak256("async-vault-uuid");

    function setUp() public {
        usdc = new MockUSDC7540();
        usdc.transfer(alice, 200_000e6);
        usdc.transfer(bob, 200_000e6);

        vm.startPrank(registry);
        vault = new EwpgERC7540(usdc, "Registerwerk Async Fund", "RWAF", registry, ASSET_ID);
        vault.whitelist(alice);
        vault.whitelist(bob);
        vm.stopPrank();
    }

    // ── Deposit request / fulfill ─────────────────────────────────────────────

    function test_requestDeposit_createsRequest() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), 10_000e6);
        uint256 requestId = vault.requestDeposit(10_000e6, alice, alice);
        vm.stopPrank();

        (uint256 assets, address controller, address owner, bool pending) = vault.depositRequest(requestId);
        assertEq(assets, 10_000e6);
        assertEq(controller, alice);
        assertEq(owner, alice);
        assertTrue(pending);
    }

    function test_fulfillDepositRequest_mintsShares() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), 10_000e6);
        uint256 requestId = vault.requestDeposit(10_000e6, alice, alice);
        vm.stopPrank();

        // Strike NAV first
        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));

        vm.prank(registry);
        vault.fulfillDepositRequest(requestId);

        // Claimable, not yet delivered: the vault holds the freshly issued shares.
        assertEq(vault.balanceOf(alice), 0);
        assertEq(vault.balanceOf(address(vault)), 10_000e6);
        assertEq(vault.claimableDepositRequest(requestId, alice), 10_000e6);
        _claimDeposit(alice);
        assertEq(vault.balanceOf(alice), 10_000e6);
        (,,, bool pending) = vault.depositRequest(requestId);
        assertFalse(pending);
    }

    function test_fulfillDepositRequest_revertsIfAlreadyFulfilled() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), 5_000e6);
        uint256 requestId = vault.requestDeposit(5_000e6, alice, alice);
        vm.stopPrank();

        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));
        vm.prank(registry);
        vault.fulfillDepositRequest(requestId);

        vm.prank(registry);
        vm.expectRevert("EwpgERC7540: not pending");
        vault.fulfillDepositRequest(requestId);
    }

    // ── Settlement delay ──────────────────────────────────────────────────────

    function test_settlementDelay_preventsEarlyFulfillment() public {
        vm.prank(registry);
        vault.setMinSettlementDelay(3600); // 1 hour

        vm.startPrank(alice);
        usdc.approve(address(vault), 10_000e6);
        uint256 requestId = vault.requestDeposit(10_000e6, alice, alice);
        vm.stopPrank();

        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));

        vm.prank(registry);
        vm.expectRevert("EwpgERC7540: settlement delay not elapsed");
        vault.fulfillDepositRequest(requestId);

        // Advance time
        vm.warp(block.timestamp + 3601);
        vm.prank(registry);
        vault.fulfillDepositRequest(requestId);
        assertEq(vault.maxDeposit(alice), 10_000e6);
    }

    // ── Redeem request / fulfill ──────────────────────────────────────────────

    function test_requestRedeem_thenFulfill_returnsAssets() public {
        // First deposit to get shares
        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));

        vm.startPrank(alice);
        usdc.approve(address(vault), 10_000e6);
        uint256 depReqId = vault.requestDeposit(10_000e6, alice, alice);
        vm.stopPrank();

        vm.prank(registry);
        vault.fulfillDepositRequest(depReqId);
        _claimDeposit(alice);

        uint256 shares = vault.balanceOf(alice);
        assertGt(shares, 0);

        // Now redeem
        vm.startPrank(alice);
        vault.approve(address(vault), shares);
        uint256 redeemReqId = vault.requestRedeem(shares, alice, alice);
        vm.stopPrank();

        uint256 usdcBefore = usdc.balanceOf(alice);
        vm.prank(registry);
        vault.fulfillRedeemRequest(redeemReqId);
        assertEq(usdc.balanceOf(alice), usdcBefore, "cash is reserved until claimed");
        assertEq(vault.reservedRedeemAssets(), shares);
        _claimRedeem(alice);
        uint256 usdcAfter = usdc.balanceOf(alice);
        assertGt(usdcAfter, usdcBefore);
    }

    // ── Cancel ────────────────────────────────────────────────────────────────

    function test_cancelDepositRequest_returnsAssets() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), 5_000e6);
        uint256 requestId = vault.requestDeposit(5_000e6, alice, alice);
        vm.stopPrank();

        uint256 usdcBefore = usdc.balanceOf(alice);
        vm.prank(alice);
        vault.cancelDepositRequest(requestId);
        assertEq(usdc.balanceOf(alice), usdcBefore + 5_000e6);
    }

    // ── Factory ───────────────────────────────────────────────────────────────

    function test_factory_deploysErc7540ViaDeployVault() public {
        factory = new AssetTokenFactory(registry);
        vm.startPrank(registry);
        AssetTokenFactoryBootstrap.configure(factory, registry);
        vm.stopPrank();
        vm.prank(registry);
        address vaultAddr = factory.deployVault(5, "Async Fund", "AF", ASSET_ID, address(usdc));
        EwpgERC7540 deployed = EwpgERC7540(vaultAddr);
        assertEq(deployed.assetId(), ASSET_ID);
    }

    // ── Regression: redemption authorization, NAV requirement, self-custody ───

    function test_strangerCannotRequestRedeemForOthers() public {
        _depositFor(alice, 1000e6);

        address mallory = makeAddr("mallory");
        vm.prank(mallory);
        vm.expectRevert(); // ERC20InsufficientAllowance
        vault.requestRedeem(100e6, mallory, alice);
    }

    function test_approvedOperatorCanRequestRedeem() public {
        _depositFor(alice, 1000e6);
        uint256 aliceShares = vault.balanceOf(alice);

        address operator = makeAddr("operator");
        vm.prank(alice);
        vault.approve(operator, aliceShares);

        vm.prank(operator);
        uint256 requestId = vault.requestRedeem(aliceShares, alice, alice);

        // Shares moved into vault self-custody (exempt from whitelist)
        assertEq(vault.balanceOf(alice), 0);
        assertEq(vault.balanceOf(address(vault)), aliceShares);
        (,, address owner, bool pending) = vault.redeemRequest(requestId);
        assertEq(owner, alice);
        assertTrue(pending);
    }

    function test_fulfillWithoutNavStrikeReverts() public {
        // No NAV ever struck — fulfilling a deposit at the implicit 1:1
        // pre-strike rate must be impossible for a regulated fund.
        vm.startPrank(alice);
        usdc.approve(address(vault), 1000e6);
        uint256 requestId = vault.requestDeposit(1000e6, alice, alice);
        vm.stopPrank();

        vm.prank(registry);
        vm.expectRevert("EwpgERC7540: NAV not struck");
        vault.fulfillDepositRequest(requestId);
    }

    function test_synchronousPathsOnlyWorkAsClaims() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), type(uint256).max);
        vm.expectRevert("EwpgERC7540: exceeds claimable");
        vault.deposit(1000e6, alice);
        vm.expectRevert("EwpgERC7540: exceeds claimable");
        vault.mint(1000e6, alice);
        vm.expectRevert("EwpgERC7540: exceeds claimable");
        vault.withdraw(1, alice, alice);
        vm.expectRevert("EwpgERC7540: exceeds claimable");
        vault.redeem(1, alice, alice);
        vm.stopPrank();

        vm.expectRevert(EwpgERC7540.AsyncOnly.selector);
        vault.previewDeposit(1);
        vm.expectRevert(EwpgERC7540.AsyncOnly.selector);
        vault.previewMint(1);
        vm.expectRevert(EwpgERC7540.AsyncOnly.selector);
        vault.previewWithdraw(1);
        vm.expectRevert(EwpgERC7540.AsyncOnly.selector);
        vault.previewRedeem(1);
    }

    function test_synchronousErc4626MaximumsAreZero() public view {
        assertEq(vault.maxDeposit(alice), 0);
        assertEq(vault.maxMint(alice), 0);
        assertEq(vault.maxWithdraw(alice), 0);
        assertEq(vault.maxRedeem(alice), 0);
    }

    // ── Regression T1-04: pending subscriptions are escrow, not fund assets ───

    function test_redemptionCannotBePaidFromPendingDeposits() public {
        _depositFor(alice, 100e6);
        vm.prank(registry);
        vault.setNavPerShare(1.5e18, block.timestamp, bytes32(0));

        vm.startPrank(bob);
        usdc.approve(address(vault), 100e6);
        uint256 bobDeposit = vault.requestDeposit(100e6, bob, bob);
        vm.stopPrank();

        assertEq(vault.pendingDepositAssets(), 100e6);
        assertEq(vault.totalAssets(), 100e6, "pending subscription must not count as AUM");

        vm.prank(alice);
        uint256 aliceRedeem = vault.requestRedeem(100e6, alice, alice);
        // 150 owed at NAV 1.5, only 100 settled — the extra 50 would be bob's money
        vm.prank(registry);
        vm.expectRevert("EwpgERC7540: insufficient settled liquidity");
        vault.fulfillRedeemRequest(aliceRedeem);

        uint256 bobBefore = usdc.balanceOf(bob);
        vm.prank(bob);
        vault.cancelDepositRequest(bobDeposit);
        assertEq(usdc.balanceOf(bob), bobBefore + 100e6);
        assertEq(vault.pendingDepositAssets(), 0);
        assertEq(vault.totalAssets(), 100e6);
    }

    function test_pendingDepositAssetsTrackedThroughFulfil() public {
        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));
        vm.startPrank(alice);
        usdc.approve(address(vault), 300e6);
        uint256 a = vault.requestDeposit(100e6, alice, alice);
        vault.requestDeposit(200e6, alice, alice);
        vm.stopPrank();
        assertEq(vault.pendingDepositAssets(), 300e6);
        assertEq(vault.totalAssets(), 0);

        vm.prank(registry);
        vault.fulfillDepositRequest(a);
        assertEq(vault.pendingDepositAssets(), 200e6);
        assertEq(vault.totalAssets(), 100e6);
    }

    // ── Regression T1-05: frozen owner / payer — freeze-in-place ──────────────

    function test_frozenOwnerCannotCancelOwnDeposit() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), 100e6);
        uint256 id = vault.requestDeposit(100e6, alice, alice);
        vm.stopPrank();
        vm.startPrank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));
        vault.freezeAddress(alice, "sanctions");
        vm.expectRevert("EwpgERC7540: owner is frozen");
        vault.fulfillDepositRequest(id);
        vm.expectRevert("EwpgERC7540: refund recipient is frozen");
        vault.cancelDepositRequest(id);
        vm.stopPrank();
        vm.prank(alice);
        vm.expectRevert("EwpgERC7540: refund recipient is frozen");
        vault.cancelDepositRequest(id);
        assertEq(usdc.balanceOf(address(vault)), 100e6, "subscription stays escrowed");
    }

    function test_fulfilRedeemRefusesFrozenOwner() public {
        _depositFor(alice, 1000e6);
        vm.prank(alice);
        uint256 r = vault.requestRedeem(1000e6, alice, alice);
        vm.prank(registry);
        vault.freezeAddress(alice, "sanctions");

        uint256 before = usdc.balanceOf(alice);
        vm.prank(registry);
        vm.expectRevert("EwpgERC7540: owner is frozen");
        vault.fulfillRedeemRequest(r);
        // cancel returns shares to the frozen owner -> blocked by the share hook
        vm.prank(registry);
        vm.expectRevert("EwpgCompliance: recipient is frozen");
        vault.cancelRedeemRequest(r);
        assertEq(usdc.balanceOf(alice), before, "sanctioned owner must not be paid");
        assertEq(vault.balanceOf(address(vault)), 1000e6, "shares stay escrowed");
    }

    function test_forcedOpsOnVaultCustodyRevert() public {
        _depositFor(alice, 1000e6);
        _depositFor(bob, 1000e6);
        vm.prank(alice);
        vault.requestRedeem(1000e6, alice, alice);
        vm.prank(bob);
        uint256 bobRedeem = vault.requestRedeem(1000e6, bob, bob);
        address victim = makeAddr("victim");

        vm.startPrank(registry);
        vault.whitelist(victim);
        vault.freezeAddress(alice, "sanctions");
        vm.expectRevert("EwpgERC7540: vault custody is not force-movable");
        vault.forcedTransfer(address(vault), victim, 1000e6, "confiscate");
        vm.expectRevert("EwpgERC7540: vault custody is not force-movable");
        vault.forceBurn(address(vault), 1000e6, "confiscate");
        vm.expectRevert("EwpgERC7540: vault custody is not force-movable");
        vault.forcedApprove(address(vault), victim, 1000e6, "confiscate");
        vault.fulfillRedeemRequest(bobRedeem); // bob's redemption stays fundable
        vm.stopPrank();
        _claimRedeem(bob);
        assertEq(usdc.balanceOf(bob), 200_000e6);
    }

    function test_forceCancelRedeemMovesEscrowAndLeavesOthersFundable() public {
        _depositFor(alice, 1000e6);
        _depositFor(bob, 1000e6);
        vm.prank(alice);
        uint256 aliceRedeem = vault.requestRedeem(1000e6, alice, alice);
        vm.prank(bob);
        uint256 bobRedeem = vault.requestRedeem(1000e6, bob, bob);
        address blocked = makeAddr("blockedAssetsAccount"); // not whitelisted: forced leg bypasses it

        vm.startPrank(registry);
        vault.freezeAddress(alice, "sanctions");
        vm.expectEmit(true, true, false, true, address(vault));
        emit EwpgERC7540.ForcedRequestCancelled(aliceRedeem, blocked, "court order 1");
        vault.forceCancelRedeemRequest(aliceRedeem, blocked, "court order 1");
        assertEq(vault.balanceOf(blocked), 1000e6);
        (,,, bool pending) = vault.redeemRequest(aliceRedeem);
        assertFalse(pending);
        vm.expectRevert("EwpgERC7540: not pending");
        vault.fulfillRedeemRequest(aliceRedeem);
        vault.fulfillRedeemRequest(bobRedeem);
        vm.stopPrank();
        _claimRedeem(bob);
        assertEq(vault.balanceOf(address(vault)), 0);
        assertEq(usdc.balanceOf(bob), 200_000e6);
    }

    function test_forceCancelDepositMovesEscrowAndReleasesPending() public {
        vm.startPrank(alice);
        usdc.approve(address(vault), 100e6);
        uint256 id = vault.requestDeposit(100e6, alice, alice);
        vm.stopPrank();
        address blocked = makeAddr("blockedAssetsAccount");

        vm.prank(makeAddr("mallory"));
        vm.expectRevert("EwpgCompliance: caller is not registry");
        vault.forceCancelDepositRequest(id, blocked, "x");

        vm.startPrank(registry);
        vault.freezeAddress(alice, "sanctions");
        vm.expectRevert("EwpgERC7540: invalid destination");
        vault.forceCancelDepositRequest(id, address(vault), "x");
        vault.forceCancelDepositRequest(id, blocked, "court order 2");
        vm.stopPrank();
        assertEq(usdc.balanceOf(blocked), 100e6);
        assertEq(vault.pendingDepositAssets(), 0);
        (,,, bool pending) = vault.depositRequest(id);
        assertFalse(pending);
    }

    // ── Regression T1-06: who may fund a request ─────────────────────────────

    function test_frozenOperatorCannotRequestDeposit() public {
        address delegate = makeAddr("frozenDelegate");
        vm.prank(bob);
        vault.setOperator(delegate, true);
        vm.prank(registry);
        vault.freezeAddress(delegate, "sanctions");
        vm.prank(delegate);
        vm.expectRevert("EwpgERC7540: caller is frozen");
        vault.requestDeposit(500e6, bob, bob);
    }

    function test_frozenOwnerCannotBeSubscribedFor() public {
        vm.prank(bob);
        vault.setOperator(alice, true);
        vm.prank(registry);
        vault.freezeAddress(bob, "sanctions");
        vm.prank(alice);
        vm.expectRevert("EwpgERC7540: owner is frozen");
        vault.requestDeposit(500e6, alice, bob);
    }

    /// @notice The assets come from `owner`, so an allowance given to the vault must never be usable by a
    ///         third party to pull another investor's money into a request it controls.
    function test_strangerCannotFundARequestFromAnotherOwnersAllowance() public {
        vm.prank(bob);
        usdc.approve(address(vault), type(uint256).max);
        address mallory = makeAddr("mallory");
        vm.prank(mallory);
        vm.expectRevert("EwpgERC7540: not controller or operator");
        vault.requestDeposit(500e6, mallory, bob);
        assertEq(usdc.balanceOf(bob), 200_000e6);
    }

    function test_cancelRefundsTheOwner() public {
        vm.prank(bob);
        vault.setOperator(alice, true);
        vm.prank(bob);
        usdc.approve(address(vault), 500e6);
        vm.prank(alice);
        uint256 id = vault.requestDeposit(500e6, alice, bob);
        uint256 aliceBefore = usdc.balanceOf(alice);
        vm.prank(alice); // the controller may cancel; the money goes back to its owner
        vault.cancelDepositRequest(id);
        assertEq(usdc.balanceOf(bob), 200_000e6);
        assertEq(usdc.balanceOf(alice), aliceBefore);
    }

    // ── H15: deposit cap, received-amount accounting, frozen operator ────────────────────

    /// @notice H15 (red-first): `setDepositCap` used to be dead on the async vault — `maxDeposit` is 0
    ///         for the (disabled) synchronous path and {requestDeposit} never looked at the cap.
    function test_requestDeposit_enforcesTheDepositCap() public {
        vm.prank(registry);
        vault.setDepositCap(1_000e6);

        vm.startPrank(alice);
        usdc.approve(address(vault), type(uint256).max);
        vm.expectRevert("EwpgERC7540: deposit cap exceeded");
        vault.requestDeposit(1_001e6, alice, alice);
        vault.requestDeposit(1_000e6, alice, alice); // exactly the cap fits
        vm.stopPrank();
        assertEq(vault.maxRequestDeposit(alice), 0);
    }

    /// @notice The cap counts pending requests, not just settled assets — otherwise N investors could
    ///         each request the whole headroom before the operator fulfils any of them.
    function test_depositCap_countsPendingRequestsAndFrees_onCancelAndFulfilment() public {
        vm.prank(registry);
        vault.setDepositCap(1_000e6);
        vm.startPrank(alice);
        usdc.approve(address(vault), type(uint256).max);
        uint256 first = vault.requestDeposit(600e6, alice, alice);
        vm.stopPrank();
        assertEq(vault.maxRequestDeposit(bob), 400e6);

        vm.startPrank(bob);
        usdc.approve(address(vault), type(uint256).max);
        vm.expectRevert("EwpgERC7540: deposit cap exceeded");
        vault.requestDeposit(401e6, bob, bob);
        vm.stopPrank();

        vm.prank(alice);
        vault.cancelDepositRequest(first);
        assertEq(vault.maxRequestDeposit(bob), 1_000e6, "cancelled escrow frees the headroom");

        // A fulfilled request moves from pending to settled assets: the headroom stays consumed.
        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));
        vm.prank(bob);
        uint256 second = vault.requestDeposit(700e6, bob, bob);
        vm.prank(registry);
        vault.fulfillDepositRequest(second);
        assertEq(vault.maxRequestDeposit(alice), 300e6);
    }

    function test_depositCap_zeroMeansUnlimited() public view {
        assertEq(vault.maxRequestDeposit(alice), type(uint256).max);
    }

    /// @notice H15 (red-first): the request, the pending escrow and the shares minted at fulfilment
    ///         were booked from the *requested* amount. With a fee-on-transfer underlying that
    ///         mints shares for cash the vault never received.
    function test_requestDeposit_booksTheReceivedAmountForAFeeOnTransferUnderlying() public {
        FeeOnTransferToken7540 feeToken = new FeeOnTransferToken7540();
        vm.startPrank(registry);
        EwpgERC7540 feeVault = new EwpgERC7540(feeToken, "Fee Fund", "FF", registry, ASSET_ID);
        feeVault.whitelist(alice);
        feeVault.setNavPerShare(1e18, block.timestamp, bytes32(0));
        vm.stopPrank();
        feeToken.transfer(alice, 100_000e6);

        vm.startPrank(alice);
        feeToken.approve(address(feeVault), type(uint256).max);
        uint256 id = feeVault.requestDeposit(1_000e6, alice, alice);
        vm.stopPrank();

        (uint256 booked,,,) = feeVault.depositRequest(id);
        assertEq(feeToken.balanceOf(address(feeVault)), 990e6, "the vault received the amount net of the fee");
        assertEq(booked, 990e6, "request booked at the requested, not the received, amount");
        assertEq(feeVault.pendingDepositAssets(), 990e6);

        vm.prank(registry);
        feeVault.fulfillDepositRequest(id);
        assertEq(feeVault.maxMint(alice), 990e6, "no shares for cash that never arrived");
        assertEq(feeVault.totalAssets(), feeToken.balanceOf(address(feeVault)));
    }

    /// @notice H15 (red-first): a delegate that was frozen after receiving a share allowance could still
    ///         lock the owner's shares into a redemption request.
    function test_requestRedeem_revertsForAFrozenOperator() public {
        _depositFor(alice, 1000e6);
        uint256 aliceShares = vault.balanceOf(alice);
        address delegate = makeAddr("delegate");
        vm.prank(alice);
        vault.approve(delegate, aliceShares);
        vm.prank(registry);
        vault.freezeAddress(delegate, "sanctions");

        vm.prank(delegate);
        vm.expectRevert("EwpgERC7540: caller is frozen");
        vault.requestRedeem(aliceShares, alice, alice);
        assertEq(vault.balanceOf(alice), aliceShares, "owner's shares untouched");
    }

    // ── EIP-7540 / ERC-7575 conformance ───────────────────────────────────────

    function test_interfaceIds_matchTheEips() public view {
        assertEq(type(IERC7540Operator).interfaceId, bytes4(0xe3bc4e65));
        bytes4[5] memory supported = [bytes4(0x01ffc9a7), 0xe3bc4e65, 0xce3bbe50, 0x620ee8e4, 0x2f0a18c5];
        for (uint256 i = 0; i < supported.length; i++) {
            assertTrue(vault.supportsInterface(supported[i]));
        }
        assertFalse(vault.supportsInterface(0xffffffff));
        assertEq(vault.share(), address(vault));
    }

    function test_requestEventsAndViews_followTheEip() public {
        vm.prank(alice);
        usdc.approve(address(vault), 100e6);
        vm.expectEmit(address(vault));
        emit IERC7540Deposit.DepositRequest(alice, alice, 1, alice, 100e6);
        vm.prank(alice);
        uint256 id = vault.requestDeposit(100e6, alice, alice);
        assertEq(vault.pendingDepositRequest(id, alice), 100e6);
        assertEq(vault.pendingDepositRequest(id, bob), 0, "only for its controller");
        assertEq(vault.claimableDepositRequest(id, alice), 0);

        _strike(1e18);
        vm.prank(registry);
        vault.fulfillDepositRequest(id);
        assertEq(vault.pendingDepositRequest(id, alice), 0);
        assertEq(vault.claimableDepositRequest(id, alice), 100e6);
    }

    /// @notice Two fulfilments at different prices are claimed oldest first, each at its own price.
    function test_claimsDrawOldestFirstAtEachRequestsPrice() public {
        uint256 first = _fulfilledDeposit(alice, 100e6, 1e18); // 100 shares
        uint256 second = _fulfilledDeposit(alice, 100e6, 2e18); // 50 shares
        assertEq(vault.maxDeposit(alice), 200e6);
        assertEq(vault.maxMint(alice), 150e6);

        vm.prank(alice);
        uint256 shares = vault.deposit(150e6, alice, alice);
        assertEq(shares, 100e6 + 25e6);
        assertEq(vault.claimableDepositRequest(first, alice), 0);
        assertEq(vault.claimableDepositRequest(second, alice), 50e6);

        vm.prank(alice);
        uint256 assets = vault.mint(25e6, alice, alice);
        assertEq(assets, 50e6);
        assertEq(vault.maxDeposit(alice), 0);
        assertEq(vault.maxMint(alice), 0);
        assertEq(vault.balanceOf(alice), 150e6);
        assertEq(vault.balanceOf(address(vault)), 0);
    }

    function test_redemptionClaims_byWithdrawAndRedeem_paySharesPrice() public {
        _depositFor(alice, 300e6);
        vm.startPrank(alice);
        uint256 r = vault.requestRedeem(300e6, alice, alice);
        vm.stopPrank();
        _strike(1e18);
        vm.prank(registry);
        vault.fulfillRedeemRequest(r);
        assertEq(vault.totalAssets(), 0, "reserved cash is no longer fund assets");
        assertEq(vault.claimableRedeemRequest(r, alice), 300e6);

        uint256 before = usdc.balanceOf(alice);
        vm.startPrank(alice);
        assertEq(vault.withdraw(100e6, alice, alice), 100e6);
        assertEq(vault.redeem(200e6, alice, alice), 200e6);
        vm.stopPrank();
        assertEq(usdc.balanceOf(alice) - before, 300e6);
        assertEq(vault.reservedRedeemAssets(), 0);
    }

    function test_operatorMayClaim_strangerMayNot() public {
        _fulfilledDeposit(alice, 100e6, 1e18);
        address mallory = makeAddr("mallory");
        vm.prank(mallory);
        vm.expectRevert("EwpgERC7540: not controller or operator");
        vault.deposit(100e6, mallory, alice);

        address op = makeAddr("op");
        vm.expectEmit(address(vault));
        emit IERC7540Operator.OperatorSet(alice, op, true);
        vm.prank(alice);
        vault.setOperator(op, true);
        vm.prank(op);
        vault.deposit(100e6, alice, alice);
        assertEq(vault.balanceOf(alice), 100e6);
    }

    function test_claimRefusesUnlistedReceiverFrozenControllerAndPause() public {
        _fulfilledDeposit(alice, 100e6, 1e18);
        vm.prank(alice);
        vm.expectRevert("EwpgERC4626: recipient not whitelisted");
        vault.deposit(100e6, makeAddr("stranger"), alice);

        vm.prank(registry);
        vault.pause();
        assertEq(vault.maxDeposit(alice), 0);
        vm.prank(alice);
        vm.expectRevert("EwpgERC7540: paused");
        vault.deposit(100e6, alice, alice);

        vm.startPrank(registry);
        vault.unpause();
        vault.freezeAddress(alice, "sanctions");
        vm.stopPrank();
        assertEq(vault.maxMint(alice), 0);
        vm.prank(alice);
        vm.expectRevert("EwpgERC7540: caller is frozen");
        vault.deposit(100e6, bob, alice);
    }

    function test_registryCanReleaseAFrozenControllersClaimableBalances() public {
        _depositFor(alice, 200e6);
        vm.prank(alice);
        uint256 red = vault.requestRedeem(200e6, alice, alice);
        uint256 dep = _fulfilledDeposit(alice, 100e6, 1e18);
        vm.startPrank(registry);
        vault.fulfillRedeemRequest(red);
        vault.freezeAddress(alice, "sanctions");
        address blocked = makeAddr("blockedAssetsAccount");

        vm.expectEmit(true, true, false, true, address(vault));
        emit EwpgERC7540.ForcedClaimableRelease(dep, blocked, "court order");
        vault.forceReleaseClaimableDeposit(dep, blocked, "court order");
        vault.forceReleaseClaimableRedeem(red, blocked, "court order");
        vm.expectRevert("EwpgERC7540: nothing claimable");
        vault.forceReleaseClaimableDeposit(dep, blocked, "again");
        vm.stopPrank();

        assertEq(vault.balanceOf(blocked), 100e6);
        assertEq(usdc.balanceOf(blocked), 200e6);
        assertEq(vault.reservedRedeemAssets(), 0);
        assertEq(vault.balanceOf(address(vault)), 0);

        vm.prank(makeAddr("mallory"));
        vm.expectRevert("EwpgCompliance: caller is not registry");
        vault.forceReleaseClaimableDeposit(dep, blocked, "x");
    }

    /// @notice Claiming in arbitrary chunks, by either claim function, never creates or strands value:
    ///         the controller ends with exactly the shares that were issued for the fulfilments.
    function testFuzz_partialClaimsConserveEveryShare(uint96 a1, uint96 a2, uint64 nav2, uint96[8] calldata chunks)
        public
    {
        uint256 first = bound(a1, 1e6, 1_000e6);
        uint256 second = bound(a2, 1e6, 1_000e6);
        uint256 price = bound(nav2, 0.5e18, 3e18);
        _fulfilledDeposit(alice, first, 1e18);
        _fulfilledDeposit(alice, second, price);
        uint256 issued = vault.balanceOf(address(vault));

        vm.startPrank(alice);
        for (uint256 i = 0; i < chunks.length; i++) {
            if (i % 2 == 0 && vault.maxDeposit(alice) > 0) {
                vault.deposit(bound(chunks[i], 1, vault.maxDeposit(alice)), alice, alice);
            } else if (vault.maxMint(alice) > 0) {
                vault.mint(bound(chunks[i], 1, vault.maxMint(alice)), alice, alice);
            }
        }
        if (vault.maxDeposit(alice) > 0) vault.deposit(vault.maxDeposit(alice), alice, alice);
        if (vault.maxMint(alice) > 0) vault.mint(vault.maxMint(alice), alice, alice);
        vm.stopPrank();

        assertEq(vault.balanceOf(alice), issued);
        assertEq(vault.balanceOf(address(vault)), 0);
        assertEq(vault.maxDeposit(alice), 0);
        assertEq(vault.maxMint(alice), 0);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    function _strike(uint256 nav) internal {
        vm.prank(registry);
        vault.setNavPerShare(nav, block.timestamp, bytes32(0));
    }

    function _fulfilledDeposit(address investor, uint256 assets, uint256 nav) internal returns (uint256 id) {
        _strike(nav);
        vm.startPrank(investor);
        usdc.approve(address(vault), assets);
        id = vault.requestDeposit(assets, investor, investor);
        vm.stopPrank();
        vm.prank(registry);
        vault.fulfillDepositRequest(id);
    }

    function _claimDeposit(address controller) internal {
        uint256 claimable = vault.maxDeposit(controller);
        vm.prank(controller);
        vault.deposit(claimable, controller, controller);
    }

    function _claimRedeem(address controller) internal {
        uint256 claimable = vault.maxRedeem(controller);
        vm.prank(controller);
        vault.redeem(claimable, controller, controller);
    }

    // ── Helpers for regression tests ──────────────────────────────────────────

    function _depositFor(address investor, uint256 assets) internal {
        vm.prank(registry);
        vault.setNavPerShare(1e18, block.timestamp, bytes32(0));
        vm.startPrank(investor);
        usdc.approve(address(vault), assets);
        uint256 requestId = vault.requestDeposit(assets, investor, investor);
        vm.stopPrank();
        vm.prank(registry);
        vault.fulfillDepositRequest(requestId);
        _claimDeposit(investor);
    }
}
