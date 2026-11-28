// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

/// @title IERC3525Metadata — the ERC-3525 metadata extension, ERC-165 identifier 0xe1600902
interface IERC3525Metadata {
    /// @notice URI of the contract-level metadata document ("" if none).
    function contractURI() external view returns (string memory);

    /// @notice URI of the metadata document of `slot` ("" if none).
    function slotURI(uint256 slot) external view returns (string memory);
}
