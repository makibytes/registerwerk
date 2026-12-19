// SPDX-License-Identifier: MIT
pragma solidity ^0.8.27;

import {Ownable} from "@openzeppelin/contracts/access/Ownable.sol";
import {Ownable2Step} from "@openzeppelin/contracts/access/Ownable2Step.sol";
import {IClaimIssuer} from "./interfaces/IClaimIssuer.sol";
import {IIdentity} from "./interfaces/IIdentity.sol";

/// @title RegistryClaimIssuer
/// @notice Claim issuer for ONCHAINID claims (KYC, AML, …) whose validity rests on its **owner's**
///         authority instead of an ECDSA signature stored with each claim. The owner — a
///         `RegistryAccount`, so hybrid ECDSA + post-quantum — records a claim here; T-REX
///         identity registries and the `PermissionOracle` ask {isClaimValid} as they would ask an
///         ONCHAINID `ClaimIssuer`, and get the recorded answer. The claim's signature bytes on the
///         identity are not read and can be empty.
///
///         **Why recorded and not signed.** `isClaimValid` runs on every token transfer and gated
///         call. A post-quantum signature check there would cost about 0.8M gas per claim topic
///         each time, and storing a 7,856-byte signature on an identity would cost millions more.
///         Recording moves the one expensive check to the operation that issues the claim, which
///         can issue many claims at once.
///
///         Register it as a trusted issuer like any other (`EcosystemTrustedIssuersRegistry`, the
///         T-REX trusted-issuers registry). `Identity.addClaim` asks the issuer before storing a
///         claim, so {registerClaim} comes first.
contract RegistryClaimIssuer is Ownable2Step, IClaimIssuer {
    /// @notice Value to store as the claim's `scheme` on the identity; informational, 1 is ECDSA.
    uint256 public constant CLAIM_SCHEME = 7913;

    enum Status {
        None,
        Valid,
        Revoked
    }

    mapping(bytes32 claimHash => Status) private _status;

    event ClaimRegistered(address indexed identity, uint256 indexed claimTopic, bytes32 indexed claimHash, bytes data);
    event ClaimRevoked(address indexed identity, uint256 indexed claimTopic, bytes32 indexed claimHash);

    error ClaimAlreadyRecorded(bytes32 claimHash);
    error ClaimNotValid(bytes32 claimHash);
    error ZeroIdentity();

    constructor(address owner_) Ownable(owner_) {}

    /// @notice The key a claim is recorded under — the same digest an ONCHAINID claim signature covers.
    function claimHash(address identity, uint256 claimTopic, bytes calldata data) public pure returns (bytes32) {
        return keccak256(abi.encode(identity, claimTopic, data));
    }

    function statusOf(address identity, uint256 claimTopic, bytes calldata data) external view returns (Status) {
        return _status[claimHash(identity, claimTopic, data)];
    }

    /// @notice Issues a claim. A revoked claim stays revoked: issue a new one with different data.
    function registerClaim(address identity, uint256 claimTopic, bytes calldata data) external onlyOwner {
        if (identity == address(0)) revert ZeroIdentity();
        bytes32 hash = claimHash(identity, claimTopic, data);
        if (_status[hash] != Status.None) revert ClaimAlreadyRecorded(hash);
        _status[hash] = Status.Valid;
        emit ClaimRegistered(identity, claimTopic, hash, data);
    }

    function revokeClaim(address identity, uint256 claimTopic, bytes calldata data) external onlyOwner {
        bytes32 hash = claimHash(identity, claimTopic, data);
        if (_status[hash] != Status.Valid) revert ClaimNotValid(hash);
        _status[hash] = Status.Revoked;
        emit ClaimRevoked(identity, claimTopic, hash);
    }

    /// @inheritdoc IClaimIssuer
    function isClaimValid(IIdentity identity, uint256 claimTopic, bytes calldata, bytes calldata data)
        external
        view
        returns (bool)
    {
        return _status[claimHash(address(identity), claimTopic, data)] == Status.Valid;
    }
}
