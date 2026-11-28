// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "./EwpgERC4626.sol";
import "../interfaces/IERC7540.sol";
import "@openzeppelin/contracts/token/ERC20/IERC20.sol";
import {IERC165} from "@openzeppelin/contracts/utils/introspection/IERC165.sol";
import {Math} from "@openzeppelin/contracts/utils/math/Math.sol";
import {SafeERC20} from "@openzeppelin/contracts/token/ERC20/utils/SafeERC20.sol";
import {ReentrancyGuardTransient} from "@openzeppelin/contracts/utils/ReentrancyGuardTransient.sol";

/// @title EwpgERC7540
/// @notice Async tokenized vault (EIP-7540) for eWpG-regulated funds with T+1 / NAV-cutoff settlement.
///
/// @dev Implements ERC-7540 (operators, asynchronous deposit and redemption) and ERC-7575 `share()`
///      on top of EwpgERC4626. A request moves through three states:
///   1. Pending: the investor calls requestDeposit / requestRedeem; assets (from `owner`) or shares are
///      escrowed in the vault.
///   2. Claimable: the registry strikes a NAV and calls fulfillDepositRequest / fulfillRedeemRequest.
///      The price is fixed here: deposit shares are minted into vault custody, redemption cash is
///      reserved (and excluded from totalAssets()).
///   3. Claimed: the controller (or its operator) calls deposit/mint or redeem/withdraw, which delivers
///      the shares or cash to a receiver. Claims draw on the controller's claimable requests oldest
///      first, each at its own fulfilment price.
///
/// @dev Request ids are unique and non-zero, so every request keeps its own dealing point and price.
/// @dev Settlement model: NAV is locked at *fulfillment time* (not request time).
///      Operators must call setNavPerShare before fulfilling requests to ensure a current strike.
///
/// @dev Forward pricing (dealing cut-off): once {setDealingCutoff} has been called, every request
///      records its *dealing point* — the first cut-off boundary strictly after the request. It may
///      only be fulfilled at a NAV that was struck at or after that point ({navStruckAt}), so a
///      request placed after the cut-off can never deal at a price that was already known (late
///      trading). Dealing points are fixed when the request is placed; changing the cut-off later
///      does not move them. While the cut-off has never been configured the vault behaves as
///      before (requests carry no dealing point): the operator must configure it before offering
///      the vault to investors.
///
/// @dev Pending subscriptions are escrow, not fund assets: `_pendingDepositAssets`
///      is excluded from totalAssets() and cannot fund a redemption payout, so a
///      redemption can never be paid out of another investor's unsettled deposit.
///
/// @dev Compliance holds are freeze-in-place: a request of a frozen owner or controller is not
///      fulfilled, nothing is claimed by or for a frozen address, and a frozen owner is not refunded;
///      the escrow stays in the vault until the address is unfrozen or the registry moves it to a
///      destination named per case: forceCancelDepositRequest / forceCancelRedeemRequest while pending,
///      forceReleaseClaimableDeposit / forceReleaseClaimableRedeem once claimable. Generic forced
///      operations on the vault's own share custody are rejected.
///
/// @dev Every function that calls the underlying token is `nonReentrant`. {requestDeposit} books the
///      balance it *received*; a token with a sender hook (ERC-777 style) could re-enter it mid-transfer
///      and have the inner deposit counted a second time in the outer one's balance delta, minting shares
///      for cash that never arrived.
contract EwpgERC7540 is
    EwpgERC4626,
    ReentrancyGuardTransient,
    IERC165,
    IERC7540Operator,
    IERC7540Deposit,
    IERC7540Redeem
{
    using SafeERC20 for IERC20;

    // ── Storage ───────────────────────────────────────────────────────────────

    struct DepositRequestData {
        uint256 assets;
        address controller;
        address owner;
        bool pending;
    }

    struct RedeemRequestData {
        uint256 shares;
        address controller;
        address owner;
        bool pending;
    }

    /// @dev What is still unclaimed of a fulfilled request: `assets` and `shares` shrink together.
    struct Claimable {
        uint256 assets;
        uint256 shares;
    }

    /// @dev A controller's fulfilled requests in fulfilment order; entries before `head` are empty.
    struct ClaimQueue {
        uint256[] requestIds;
        uint256 head;
        uint256 totalAssets;
        uint256 totalShares;
    }

    mapping(uint256 => DepositRequestData) private _depositRequests;
    mapping(uint256 => RedeemRequestData) private _redeemRequests;
    mapping(uint256 => Claimable) private _claimableDeposits;
    mapping(uint256 => Claimable) private _claimableRedeems;
    mapping(address controller => ClaimQueue) private _depositQueues;
    mapping(address controller => ClaimQueue) private _redeemQueues;
    mapping(address controller => mapping(address operator => bool)) private _operators;
    uint256 private _requestCounter;
    uint256 private _minSettlementDelay; // seconds between request and earliest fulfillment

    mapping(uint256 => uint256) private _requestTimestamps;

    /// @dev Sum of the assets of all pending deposit requests (escrow, not AUM).
    uint256 private _pendingDepositAssets;
    /// @dev Cash of fulfilled, not yet claimed redemptions (owed to controllers, not AUM).
    uint256 private _reservedRedeemAssets;

    /// @dev Dealing cut-off. Boundaries are `cutoff + k * period` seconds since the Unix epoch
    ///      (with the default 1-day period: the cut-off time of day, UTC).
    bool private _dealingCutoffConfigured;
    uint256 private _dealingCutoffSecondsOfDay;
    uint256 private _dealingPeriodSecs = 1 days;
    /// @dev Dealing point of each request (shared id space of deposit and redeem requests);
    ///      0 for requests placed before the cut-off was configured.
    mapping(uint256 => uint256) private _dealingPoints;

    // ── Events ────────────────────────────────────────────────────────────────

    /// @notice The request became claimable at `navAtFulfill`.
    event DepositRequestFulfilled(
        uint256 indexed requestId,
        uint256 assets,
        uint256 shares,
        uint256 navAtFulfill
    );
    event RedeemRequestFulfilled(
        uint256 indexed requestId,
        uint256 shares,
        uint256 assets,
        uint256 navAtFulfill
    );
    event RequestCancelled(uint256 indexed requestId, address indexed by);
    event MinSettlementDelayUpdated(uint256 oldDelay, uint256 newDelay);
    event DealingCutoffUpdated(
        uint256 oldCutoffSecondsOfDay,
        uint256 oldPeriodSecs,
        uint256 newCutoffSecondsOfDay,
        uint256 newPeriodSecs
    );
    /// @notice Registry cancelled a pending request and moved its escrow (underlying for a
    ///         deposit request, shares for a redeem request) to `to` on the stated legal basis.
    event ForcedRequestCancelled(uint256 indexed requestId, address indexed to, string legalBasis);
    /// @notice Registry moved the unclaimed part of a fulfilled request (shares of a deposit, cash of a
    ///         redemption) to `to` on the stated legal basis.
    event ForcedClaimableRelease(uint256 indexed requestId, address indexed to, string legalBasis);

    error AsyncOnly();
    /// @dev The NAV on the books was struck before the request's dealing point (forward pricing).
    error NavNotStruckAfterDealingPoint(uint256 requestId, uint256 dealingPoint, uint256 navStruckAt);

    // ── Constructor ───────────────────────────────────────────────────────────

    constructor(
        IERC20 underlying,
        string memory name,
        string memory symbol,
        address registryWallet,
        bytes32 _assetId
    ) EwpgERC4626(underlying, name, symbol, registryWallet, _assetId) {}

    // ── ERC-165 and ERC-7575 ──────────────────────────────────────────────────

    function supportsInterface(bytes4 interfaceId) public pure virtual override returns (bool) {
        return interfaceId == type(IERC165).interfaceId
            || interfaceId == type(IERC7540Operator).interfaceId // 0xe3bc4e65
            || interfaceId == 0xce3bbe50 // ERC-7540 asynchronous deposit
            || interfaceId == 0x620ee8e4 // ERC-7540 asynchronous redemption
            || interfaceId == 0x2f0a18c5; // ERC-7575
    }

    /// @notice ERC-7575: the vault is its own share token.
    function share() external view returns (address) {
        return address(this);
    }

    // ── Operators ─────────────────────────────────────────────────────────────

    function setOperator(address operator, bool approved) external override returns (bool) {
        require(operator != msg.sender, "EwpgERC7540: self operator");
        _operators[msg.sender][operator] = approved;
        emit OperatorSet(msg.sender, operator, approved);
        return true;
    }

    function isOperator(address controller, address operator) public view override returns (bool) {
        return _operators[controller][operator];
    }

    function _requireControllerOrOperator(address controller) private view {
        require(msg.sender == controller || _operators[controller][msg.sender],
                "EwpgERC7540: not controller or operator");
    }

    // ── Accounting ────────────────────────────────────────────────────────────

    /// @notice Settled fund assets: the vault's underlying balance minus pending (not yet fulfilled)
    ///         deposit escrow and the cash reserved for unclaimed redemptions.
    function totalAssets() public view override returns (uint256) {
        uint256 balance = IERC20(asset()).balanceOf(address(this));
        uint256 notFundAssets = _pendingDepositAssets + _reservedRedeemAssets;
        return balance > notFundAssets ? balance - notFundAssets : 0;
    }

    function pendingDepositAssets() external view returns (uint256) {
        return _pendingDepositAssets;
    }

    function reservedRedeemAssets() external view returns (uint256) {
        return _reservedRedeemAssets;
    }

    /// @notice Headroom under {depositCap} for new deposit requests: the cap less settled assets
    ///         and the escrow of requests still pending. `type(uint256).max` when no cap is set.
    function maxRequestDeposit(address) public view returns (uint256) {
        uint256 cap = depositCap();
        if (cap == 0) return type(uint256).max;
        uint256 committed = totalAssets() + _pendingDepositAssets;
        return committed >= cap ? 0 : cap - committed;
    }

    // ── Claim limits and previews (ERC-4626 surface of an asynchronous vault) ─

    /// @dev ERC-7540: the limits are what `controller` can claim now.
    function maxDeposit(address controller) public view override returns (uint256) {
        return _claimsBlocked(controller) ? 0 : _depositQueues[controller].totalAssets;
    }

    function maxMint(address controller) public view override returns (uint256) {
        return _claimsBlocked(controller) ? 0 : _depositQueues[controller].totalShares;
    }

    function maxRedeem(address controller) public view override returns (uint256) {
        return _claimsBlocked(controller) ? 0 : _redeemQueues[controller].totalShares;
    }

    function maxWithdraw(address controller) public view override returns (uint256) {
        return _claimsBlocked(controller) ? 0 : _redeemQueues[controller].totalAssets;
    }

    function _claimsBlocked(address controller) private view returns (bool) {
        return isPaused() || isFrozen(controller);
    }

    /// @dev ERC-7540: previews MUST revert for asynchronous flows (the price is only fixed at fulfilment).
    function previewDeposit(uint256) public pure override returns (uint256) {
        revert AsyncOnly();
    }

    function previewMint(uint256) public pure override returns (uint256) {
        revert AsyncOnly();
    }

    function previewRedeem(uint256) public pure override returns (uint256) {
        revert AsyncOnly();
    }

    function previewWithdraw(uint256) public pure override returns (uint256) {
        revert AsyncOnly();
    }

    // ── Settlement delay ──────────────────────────────────────────────────────

    function setMinSettlementDelay(uint256 delaySecs) external onlyRegistry {
        emit MinSettlementDelayUpdated(_minSettlementDelay, delaySecs);
        _minSettlementDelay = delaySecs;
    }

    function minSettlementDelay() external view returns (uint256) {
        return _minSettlementDelay;
    }

    // ── Dealing cut-off (forward pricing) ─────────────────────────────────────

    /// @notice Configures the dealing cut-off: `cutoffSecondsOfDay` (0..86399, seconds after
    ///         00:00 UTC) and the dealing period (default 1 day; boundaries are
    ///         `cutoff + k * periodSecs` since the epoch). Applies to requests placed afterwards;
    ///         existing requests keep their dealing point. The first call switches forward
    ///         pricing on for the vault.
    function setDealingCutoff(uint256 cutoffSecondsOfDay, uint256 periodSecs) external onlyRegistry {
        require(cutoffSecondsOfDay < 1 days, "EwpgERC7540: cut-off out of range");
        require(periodSecs > 0, "EwpgERC7540: zero dealing period");
        emit DealingCutoffUpdated(_dealingCutoffSecondsOfDay, _dealingPeriodSecs, cutoffSecondsOfDay, periodSecs);
        _dealingCutoffConfigured = true;
        _dealingCutoffSecondsOfDay = cutoffSecondsOfDay;
        _dealingPeriodSecs = periodSecs;
    }

    function dealingCutoffConfigured() external view returns (bool) {
        return _dealingCutoffConfigured;
    }

    function dealingCutoffSecondsOfDay() external view returns (uint256) {
        return _dealingCutoffSecondsOfDay;
    }

    function dealingPeriodSecs() external view returns (uint256) {
        return _dealingPeriodSecs;
    }

    /// @notice The dealing point a request placed in this block would get: the first cut-off
    ///         boundary strictly after `block.timestamp`. 0 while the cut-off is not configured.
    function nextDealingPoint() public view returns (uint256) {
        if (!_dealingCutoffConfigured) return 0;
        uint256 cutoff = _dealingCutoffSecondsOfDay;
        uint256 period = _dealingPeriodSecs;
        uint256 ts = block.timestamp;
        return ts < cutoff ? cutoff : cutoff + ((ts - cutoff) / period + 1) * period;
    }

    /// @notice The dealing point recorded for a deposit or redeem request; 0 if the request was
    ///         placed before the cut-off was configured (it then settles as before).
    function dealingPointOf(uint256 requestId) external view returns (uint256) {
        return _dealingPoints[requestId];
    }

    /// @dev Forward pricing: the NAV used for settlement must have been struck at or after the
    ///      request's dealing point. Trivially satisfied for requests without a dealing point.
    function _requireNavStruckAfterDealingPoint(uint256 requestId) private view {
        uint256 dealingPoint = _dealingPoints[requestId];
        uint256 struckAt = navStruckAt();
        if (struckAt < dealingPoint) revert NavNotStruckAfterDealingPoint(requestId, dealingPoint, struckAt);
    }

    // ── Deposit request ───────────────────────────────────────────────────────

    /// @notice Places a deposit request: `assets` move from `owner` into escrow (the vault needs the
    ///         owner's ERC-20 allowance), and `controller` gets the right to claim the shares. Only the
    ///         owner or its operator may call it. The request is booked at the amount the vault actually
    ///         *received* (balance delta), so a fee-on-transfer underlying cannot mint shares for cash
    ///         that never arrived, and it must fit under {depositCap} together with settled assets and
    ///         the other pending requests.
    function requestDeposit(uint256 assets, address controller, address owner)
        external
        override
        nonReentrant
        returns (uint256 requestId)
    {
        require(assets > 0, "EwpgERC7540: zero assets");
        require(controller != address(0), "EwpgERC7540: zero controller");
        _requireControllerOrOperator(owner);
        require(isWhitelisted(owner), "EwpgERC7540: owner not whitelisted");
        require(!isFrozen(msg.sender), "EwpgERC7540: caller is frozen");
        require(!isFrozen(owner), "EwpgERC7540: owner is frozen");
        require(!isFrozen(controller), "EwpgERC7540: controller is frozen");
        require(assets <= maxRequestDeposit(owner), "EwpgERC7540: deposit cap exceeded");
        // SafeERC20: tokens that signal failure by returning false (instead of
        // reverting) would otherwise leave the request recorded WITHOUT the
        // assets ever arriving — free shares at fulfillment.
        IERC20 underlying = IERC20(asset());
        uint256 balanceBefore = underlying.balanceOf(address(this));
        // slither-disable-next-line arbitrary-send-erc20 -- owner == msg.sender or authorised it as operator
        underlying.safeTransferFrom(owner, address(this), assets);
        uint256 received = underlying.balanceOf(address(this)) - balanceBefore;
        require(received > 0, "EwpgERC7540: nothing received");
        requestId = ++_requestCounter;
        _depositRequests[requestId] =
            DepositRequestData({ assets: received, controller: controller, owner: owner, pending: true });
        _pendingDepositAssets += received;
        _requestTimestamps[requestId] = block.timestamp;
        _dealingPoints[requestId] = nextDealingPoint();
        emit DepositRequest(controller, owner, requestId, msg.sender, received);
    }

    /// @notice Registry makes a pending deposit request claimable at the current NAV, which must have
    ///         been struck at or after the request's dealing point (see {setDealingCutoff}).
    function fulfillDepositRequest(uint256 requestId) external onlyRegistry {
        DepositRequestData storage req = _depositRequests[requestId];
        require(req.pending, "EwpgERC7540: not pending");
        _requireFulfillable(requestId, req.owner, req.controller);
        req.pending = false;
        _pendingDepositAssets -= req.assets;
        uint256 shares = convertToShares(req.assets);
        require(shares > 0, "EwpgERC7540: zero shares");
        // The shares are issued now, at this price, and held for the controller until claimed.
        _mint(address(this), shares);
        _claimableDeposits[requestId] = Claimable({ assets: req.assets, shares: shares });
        _enqueue(_depositQueues[req.controller], requestId, req.assets, shares);
        emit DepositRequestFulfilled(requestId, req.assets, shares, currentNavPerShare());
    }

    // ── Redeem request ────────────────────────────────────────────────────────

    /// @notice Places a redemption request. The shares are locked in the vault pending fulfilment.
    /// @dev Authorization per EIP-7540: the caller must be the share owner, its operator, or hold a
    ///      sufficient ERC-20 allowance from the owner. Without this check, anyone could lock an
    ///      arbitrary holder's shares and force their divestment at the next NAV strike.
    function requestRedeem(uint256 shares, address controller, address owner)
        external
        override
        returns (uint256 requestId)
    {
        require(shares > 0, "EwpgERC7540: zero shares");
        require(controller != address(0), "EwpgERC7540: zero controller");
        require(balanceOf(owner) >= shares, "EwpgERC7540: insufficient shares");
        require(!isFrozen(controller), "EwpgERC7540: controller is frozen");
        if (msg.sender != owner) {
            // The share legs below only see owner and vault: a delegate frozen after it was
            // authorised must not be able to act on the owner's position.
            require(!isFrozen(msg.sender), "EwpgERC7540: caller is frozen");
            if (!_operators[owner][msg.sender]) {
                _spendAllowance(owner, msg.sender, shares);
            }
        }
        _transfer(owner, address(this), shares);
        requestId = ++_requestCounter;
        _redeemRequests[requestId] =
            RedeemRequestData({ shares: shares, controller: controller, owner: owner, pending: true });
        _requestTimestamps[requestId] = block.timestamp;
        _dealingPoints[requestId] = nextDealingPoint();
        emit RedeemRequest(controller, owner, requestId, msg.sender, shares);
    }

    /// @notice Registry makes a pending redemption claimable at the current NAV, which must have been
    ///         struck at or after the request's dealing point (see {setDealingCutoff}). The cash is
    ///         reserved from settled fund assets and the escrowed shares are burned.
    function fulfillRedeemRequest(uint256 requestId) external onlyRegistry nonReentrant {
        RedeemRequestData storage req = _redeemRequests[requestId];
        require(req.pending, "EwpgERC7540: not pending");
        _requireFulfillable(requestId, req.owner, req.controller);
        req.pending = false;
        uint256 assets = convertToAssets(req.shares);
        require(assets > 0, "EwpgERC7540: zero assets");
        require(assets <= totalAssets(), "EwpgERC7540: insufficient settled liquidity");
        _reservedRedeemAssets += assets;
        _claimableRedeems[requestId] = Claimable({ assets: assets, shares: req.shares });
        _enqueue(_redeemQueues[req.controller], requestId, assets, req.shares);
        _burn(address(this), req.shares);
        emit RedeemRequestFulfilled(requestId, req.shares, assets, currentNavPerShare());
    }

    function _requireFulfillable(uint256 requestId, address owner, address controller) private view {
        require(block.timestamp >= _requestTimestamps[requestId] + _minSettlementDelay,
                "EwpgERC7540: settlement delay not elapsed");
        // A regulated fund must never settle at the implicit 1:1 pre-strike rate.
        require(currentNavPerShare() > 0, "EwpgERC7540: NAV not struck");
        _requireNavStruckAfterDealingPoint(requestId);
        require(!isFrozen(owner), "EwpgERC7540: owner is frozen");
        require(!isFrozen(controller), "EwpgERC7540: controller is frozen");
    }

    // ── Claims ────────────────────────────────────────────────────────────────

    /// @notice Claims shares for `assets` worth of `controller`'s fulfilled deposits.
    function deposit(uint256 assets, address receiver, address controller)
        public
        nonReentrant
        returns (uint256 shares)
    {
        _requireClaimable(receiver, controller, assets, _depositQueues[controller].totalAssets);
        (, shares) = _consume(_depositQueues[controller], _claimableDeposits, assets, true, Math.Rounding.Floor);
        _transfer(address(this), receiver, shares);
        emit Deposit(controller, receiver, assets, shares);
    }

    /// @notice Claims exactly `shares` of `controller`'s fulfilled deposits.
    function mint(uint256 shares, address receiver, address controller)
        public
        nonReentrant
        returns (uint256 assets)
    {
        _requireClaimable(receiver, controller, shares, _depositQueues[controller].totalShares);
        (assets,) = _consume(_depositQueues[controller], _claimableDeposits, shares, false, Math.Rounding.Ceil);
        _transfer(address(this), receiver, shares);
        emit Deposit(controller, receiver, assets, shares);
    }

    /// @dev ERC-4626 shape: a claim by the controller itself.
    function deposit(uint256 assets, address receiver) public override returns (uint256) {
        return deposit(assets, receiver, msg.sender);
    }

    function mint(uint256 shares, address receiver) public override returns (uint256) {
        return mint(shares, receiver, msg.sender);
    }

    /// @notice Claims the cash for `shares` of `controller`'s fulfilled redemptions.
    function redeem(uint256 shares, address receiver, address controller)
        public
        override
        nonReentrant
        returns (uint256 assets)
    {
        _requireClaimable(receiver, controller, shares, _redeemQueues[controller].totalShares);
        (assets,) = _consume(_redeemQueues[controller], _claimableRedeems, shares, false, Math.Rounding.Floor);
        _payOut(receiver, controller, assets, shares);
    }

    /// @notice Claims exactly `assets` of `controller`'s fulfilled redemptions.
    function withdraw(uint256 assets, address receiver, address controller)
        public
        override
        nonReentrant
        returns (uint256 shares)
    {
        _requireClaimable(receiver, controller, assets, _redeemQueues[controller].totalAssets);
        (, shares) = _consume(_redeemQueues[controller], _claimableRedeems, assets, true, Math.Rounding.Ceil);
        _payOut(receiver, controller, assets, shares);
    }

    function _payOut(address receiver, address controller, uint256 assets, uint256 shares) private {
        _reservedRedeemAssets -= assets;
        IERC20(asset()).safeTransfer(receiver, assets);
        emit Withdraw(msg.sender, receiver, controller, assets, shares);
    }

    /// @dev Share legs are also checked by the transfer hook (whitelist/freeze/pause of the receiver);
    ///      the cash leg is invisible to it, so the parties are checked here.
    function _requireClaimable(address receiver, address controller, uint256 amount, uint256 available)
        private
        view
    {
        require(amount > 0, "EwpgERC7540: zero amount");
        _requireControllerOrOperator(controller);
        require(!isPaused(), "EwpgERC7540: paused");
        require(!isFrozen(msg.sender), "EwpgERC7540: caller is frozen");
        require(!isFrozen(controller), "EwpgERC7540: controller is frozen");
        require(!isFrozen(receiver), "EwpgERC7540: receiver is frozen");
        require(amount <= available, "EwpgERC7540: exceeds claimable");
    }

    function _enqueue(ClaimQueue storage queue, uint256 requestId, uint256 assets, uint256 shares) private {
        queue.requestIds.push(requestId);
        queue.totalAssets += assets;
        queue.totalShares += shares;
    }

    /// @dev Takes `amount` (assets if `byAssets`, else shares) from the queue, oldest first, and returns
    ///      the assets and shares taken. A partly used request gives the other side pro rata, rounded
    ///      `rounding` (down for what is paid out, up for what is consumed, so the vault is never short);
    ///      using a request up always takes all of it, so nothing is lost to rounding in total. The
    ///      caller has checked that the queue holds at least `amount`.
    function _consume(
        ClaimQueue storage queue,
        mapping(uint256 => Claimable) storage claims,
        uint256 amount,
        bool byAssets,
        Math.Rounding rounding
    ) private returns (uint256 assetsTaken, uint256 sharesTaken) {
        uint256 remaining = amount;
        for (uint256 i = queue.head; remaining > 0; i++) {
            Claimable storage claim = claims[queue.requestIds[i]];
            uint256 available = byAssets ? claim.assets : claim.shares;
            if (available == 0) continue;
            uint256 assetsPart;
            uint256 sharesPart;
            if (remaining >= available) {
                (assetsPart, sharesPart) = (claim.assets, claim.shares);
                remaining -= available;
            } else if (byAssets) {
                (assetsPart, sharesPart) = (remaining, Math.mulDiv(claim.shares, remaining, available, rounding));
                remaining = 0;
            } else {
                (assetsPart, sharesPart) = (Math.mulDiv(claim.assets, remaining, available, rounding), remaining);
                remaining = 0;
            }
            claim.assets -= assetsPart;
            claim.shares -= sharesPart;
            assetsTaken += assetsPart;
            sharesTaken += sharesPart;
        }
        queue.totalAssets -= assetsTaken;
        queue.totalShares -= sharesTaken;
        _advanceHead(queue, claims);
    }

    /// @dev Skips only requests that are empty on both sides: one that is used up on one side may still
    ///      be claimable through the other claim function.
    function _advanceHead(ClaimQueue storage queue, mapping(uint256 => Claimable) storage claims) private {
        uint256 head = queue.head;
        uint256 length = queue.requestIds.length;
        while (head < length) {
            Claimable storage claim = claims[queue.requestIds[head]];
            if (claim.assets != 0 || claim.shares != 0) break;
            head++;
        }
        queue.head = head;
    }

    // ── Cancel ────────────────────────────────────────────────────────────────

    function cancelDepositRequest(uint256 requestId) external nonReentrant {
        DepositRequestData storage req = _depositRequests[requestId];
        require(req.pending, "EwpgERC7540: not pending");
        _requireMayCancel(req.controller);
        // The refund goes back to the owner, whose assets they are. A frozen owner's money stays
        // escrowed (freeze-in-place).
        require(!isFrozen(req.owner), "EwpgERC7540: refund recipient is frozen");
        req.pending = false;
        _pendingDepositAssets -= req.assets;
        IERC20(asset()).safeTransfer(req.owner, req.assets);
        emit RequestCancelled(requestId, msg.sender);
    }

    function cancelRedeemRequest(uint256 requestId) external {
        RedeemRequestData storage req = _redeemRequests[requestId];
        require(req.pending, "EwpgERC7540: not pending");
        _requireMayCancel(req.controller);
        req.pending = false;
        _transfer(address(this), req.owner, req.shares);
        emit RequestCancelled(requestId, msg.sender);
    }

    function _requireMayCancel(address controller) private view {
        require(msg.sender == registry || msg.sender == controller || _operators[controller][msg.sender],
                "EwpgERC7540: not authorised to cancel");
    }

    // ── Forced release (compliance hold release on a legal basis) ────────────
    //
    // Policy-neutral: the destination is supplied per case by the registry.
    // These are the only way to move a request's escrow or claimable balance while
    // its owner / controller is frozen; forcedTransfer / forceBurn on vault custody
    // are rejected because they would silently strand other investors' requests.

    function forceCancelDepositRequest(uint256 requestId, address to, string calldata legalBasis)
        external onlyRegistry nonReentrant
    {
        DepositRequestData storage req = _depositRequests[requestId];
        require(req.pending, "EwpgERC7540: not pending");
        _requireForceDestination(to);
        req.pending = false;
        _pendingDepositAssets -= req.assets;
        IERC20(asset()).safeTransfer(to, req.assets);
        emit ForcedRequestCancelled(requestId, to, legalBasis);
    }

    function forceCancelRedeemRequest(uint256 requestId, address to, string calldata legalBasis)
        external onlyRegistry
    {
        RedeemRequestData storage req = _redeemRequests[requestId];
        require(req.pending, "EwpgERC7540: not pending");
        _requireForceDestination(to);
        req.pending = false;
        _releaseCustodiedShares(to, req.shares);
        emit ForcedRequestCancelled(requestId, to, legalBasis);
    }

    function forceReleaseClaimableDeposit(uint256 requestId, address to, string calldata legalBasis)
        external onlyRegistry
    {
        _requireForceDestination(to);
        address controller = _depositRequests[requestId].controller;
        (, uint256 shares) = _drain(_depositQueues[controller], _claimableDeposits, requestId);
        _releaseCustodiedShares(to, shares);
        emit ForcedClaimableRelease(requestId, to, legalBasis);
    }

    function forceReleaseClaimableRedeem(uint256 requestId, address to, string calldata legalBasis)
        external onlyRegistry nonReentrant
    {
        _requireForceDestination(to);
        address controller = _redeemRequests[requestId].controller;
        (uint256 assets,) = _drain(_redeemQueues[controller], _claimableRedeems, requestId);
        _reservedRedeemAssets -= assets;
        IERC20(asset()).safeTransfer(to, assets);
        emit ForcedClaimableRelease(requestId, to, legalBasis);
    }

    function _drain(ClaimQueue storage queue, mapping(uint256 => Claimable) storage claims, uint256 requestId)
        private
        returns (uint256 assets, uint256 shares)
    {
        Claimable memory claim = claims[requestId];
        require(claim.assets != 0 || claim.shares != 0, "EwpgERC7540: nothing claimable");
        delete claims[requestId];
        queue.totalAssets -= claim.assets;
        queue.totalShares -= claim.shares;
        _advanceHead(queue, claims);
        return (claim.assets, claim.shares);
    }

    /// @dev Moves shares out of vault custody past the whitelist/freeze/pause hooks (the registry's
    ///      per-case destination decision stands in for them).
    function _releaseCustodiedShares(address to, uint256 shares) private forceOp {
        _transfer(address(this), to, shares);
    }

    function _requireForceDestination(address to) private view {
        require(to != address(0) && to != address(this), "EwpgERC7540: invalid destination");
    }

    /// @dev Vault self-custody holds every pending redeemer's escrowed shares and every unclaimed
    ///      deposit's shares; a forced operation on it would break other requests' funding.
    function _beforeForceOp(address account) internal view override {
        require(account != address(this), "EwpgERC7540: vault custody is not force-movable");
    }

    // ── Request views ─────────────────────────────────────────────────────────

    function pendingDepositRequest(uint256 requestId, address controller) external view override returns (uint256) {
        DepositRequestData storage req = _depositRequests[requestId];
        return req.pending && req.controller == controller ? req.assets : 0;
    }

    function claimableDepositRequest(uint256 requestId, address controller) external view override returns (uint256) {
        return _depositRequests[requestId].controller == controller ? _claimableDeposits[requestId].assets : 0;
    }

    function pendingRedeemRequest(uint256 requestId, address controller) external view override returns (uint256) {
        RedeemRequestData storage req = _redeemRequests[requestId];
        return req.pending && req.controller == controller ? req.shares : 0;
    }

    function claimableRedeemRequest(uint256 requestId, address controller) external view override returns (uint256) {
        return _redeemRequests[requestId].controller == controller ? _claimableRedeems[requestId].shares : 0;
    }

    // ── Registry views ────────────────────────────────────────────────────────

    function depositRequest(uint256 requestId)
        external view
        returns (uint256 assets, address controller, address owner, bool pending)
    {
        DepositRequestData storage req = _depositRequests[requestId];
        return (req.assets, req.controller, req.owner, req.pending);
    }

    function redeemRequest(uint256 requestId)
        external view
        returns (uint256 shares, address controller, address owner, bool pending)
    {
        RedeemRequestData storage req = _redeemRequests[requestId];
        return (req.shares, req.controller, req.owner, req.pending);
    }
}
