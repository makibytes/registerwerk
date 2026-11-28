// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

/// @title IERC3525Receiver — ERC-165 identifier 0x009ce20b
/// @notice A contract that declares this interface through ERC-165 is told about every value transfer into
///         one of its tokens and can refuse it by not returning the selector.
interface IERC3525Receiver {
    function onERC3525Received(
        address operator,
        uint256 fromTokenId,
        uint256 toTokenId,
        uint256 value,
        bytes calldata data
    ) external returns (bytes4);
}
