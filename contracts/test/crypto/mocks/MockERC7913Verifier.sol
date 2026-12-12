// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import {IERC7913SignatureVerifier} from "@openzeppelin/contracts/interfaces/IERC7913.sol";

/// @dev Stands in for a post-quantum verifier where a test needs signatures for hashes it computes
///      at run time: a "signature" is `keccak256(abi.encode(key, hash))`, padded to `signature`'s
///      length of choice. It proves nothing about who signed — only that the contract under test
///      hands the right key and hash to the verifier it was given.
contract MockERC7913Verifier is IERC7913SignatureVerifier {
    function verify(bytes calldata key, bytes32 hash, bytes calldata signature) external pure returns (bytes4) {
        bool ok = signature.length >= 32 && bytes32(signature[:32]) == keccak256(abi.encode(key, hash));
        return ok ? IERC7913SignatureVerifier.verify.selector : bytes4(0xffffffff);
    }
}
