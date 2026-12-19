// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import "forge-std/Test.sol";
import {SlhDsaSha2128sVerifier} from "../../src/crypto/SlhDsaSha2128sVerifier.sol";
import {SlhDsaSha2128s} from "../../src/crypto/SlhDsaSha2128s.sol";

/// @dev The library takes the signature from calldata, so tests reach it through this contract.
contract SlhDsaHarness {
    function verifyInternal(bytes32 publicKey, bytes calldata mPrime, bytes calldata signature)
        external
        view
        returns (bool)
    {
        return SlhDsaSha2128s.verifyInternal(publicKey, mPrime, signature);
    }
}

/// @notice {SlhDsaSha2128s} against the NIST ACVP FIPS 205 sigVer cases for SLH-DSA-SHA2-128s
///         (`test/vectors/slh-dsa-sha2-128s-acvp.json`: every valid case and every kind of
///         rejection, for the internal, external "pure" and one pre-hash interface).
contract SlhDsaSha2128sAcvpTest is Test {
    string constant VECTORS = "test/vectors/slh-dsa-sha2-128s-acvp.json";

    SlhDsaHarness harness = new SlhDsaHarness();

    function test_acvpVectors() public {
        uint256 count = vm.parseJsonUint(vm.readFile(VECTORS), ".count");
        assertGe(count, 15, "vector file is incomplete");
        uint256 accepted;
        for (uint256 i = 0; i < count; i++) {
            // One call per case: the memory the parsed JSON takes is released with the frame.
            if (this.checkVector(i)) accepted++;
        }
        assertGt(accepted, 0);
        assertLt(accepted, count);
    }

    function checkVector(uint256 i) external view returns (bool valid) {
        string memory json = vm.readFile(VECTORS);
        string memory at = string.concat(".vectors[", vm.toString(i), "]");
        valid = vm.parseJsonBool(json, string.concat(at, ".valid"));
        bool result = harness.verifyInternal(
            vm.parseJsonBytes32(json, string.concat(at, ".publicKey")),
            vm.parseJsonBytes(json, string.concat(at, ".message")),
            vm.parseJsonBytes(json, string.concat(at, ".signature"))
        );
        assertEq(
            result,
            valid,
            string.concat(
                "tcId ",
                vm.toString(vm.parseJsonUint(json, string.concat(at, ".tcId"))),
                ": ",
                vm.parseJsonString(json, string.concat(at, ".reason"))
            )
        );
    }
}

/// @notice What an operator does with an offline recovery key: `openssl pkeyutl -sign` over the 32-byte digest.
contract SlhDsaSha2128sOpenSslTest is Test {
    function test_acceptsASignatureMadeWithOpenSsl() public {
        string memory json = vm.readFile("test/vectors/slh-dsa-sha2-128s-openssl.json");
        bytes memory key = vm.parseJsonBytes(json, ".publicKey");
        bytes32 digest = vm.parseJsonBytes32(json, ".digest");
        bytes memory signature = vm.parseJsonBytes(json, ".signature");
        SlhDsaSha2128sVerifier verifier = new SlhDsaSha2128sVerifier();

        assertEq(verifier.verify(key, digest, signature), bytes4(0x024ad318)); // IERC7913SignatureVerifier.verify
        assertEq(verifier.verify(key, keccak256("other"), signature), bytes4(0xffffffff));
    }
}
