// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

/// @title ERC-7540 asynchronous tokenized vault interfaces
/// @dev ERC-165 identifiers per the EIP: operators 0xe3bc4e65, asynchronous deposit 0xce3bbe50,
///      asynchronous redemption 0x620ee8e4; ERC-7575 (`share()`) 0x2f0a18c5.
interface IERC7540Operator {
    event OperatorSet(address indexed controller, address indexed operator, bool approved);

    function setOperator(address operator, bool approved) external returns (bool);
    function isOperator(address controller, address operator) external view returns (bool status);
}

interface IERC7540Deposit {
    event DepositRequest(
        address indexed controller, address indexed owner, uint256 indexed requestId, address sender, uint256 assets);

    function requestDeposit(uint256 assets, address controller, address owner) external returns (uint256 requestId);
    function pendingDepositRequest(uint256 requestId, address controller) external view returns (uint256 pendingAssets);
    function claimableDepositRequest(uint256 requestId, address controller)
        external
        view
        returns (uint256 claimableAssets);
}

interface IERC7540Redeem {
    event RedeemRequest(
        address indexed controller, address indexed owner, uint256 indexed requestId, address sender, uint256 shares);

    function requestRedeem(uint256 shares, address controller, address owner) external returns (uint256 requestId);
    function pendingRedeemRequest(uint256 requestId, address controller) external view returns (uint256 pendingShares);
    function claimableRedeemRequest(uint256 requestId, address controller)
        external
        view
        returns (uint256 claimableShares);
}

/// @dev The claim functions of an asynchronous deposit vault (the two ERC-4626 shapes of redeem/withdraw
///      keep their signatures, with the third argument meaning `controller`).
interface IERC7540DepositClaim {
    function deposit(uint256 assets, address receiver, address controller) external returns (uint256 shares);
    function mint(uint256 shares, address receiver, address controller) external returns (uint256 assets);
}
