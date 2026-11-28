// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import {EwpgConfidentialBase} from "../confidential/EwpgConfidentialBase.sol";
import "@openzeppelin/contracts/access/Ownable2Step.sol";
import "../confidential/ConfidentialERC20.sol";
import "../confidential/ConfidentialERC3643.sol";

/**
 * @title EwpgConfidentialFactory
 * @notice CREATE2 factory for Zama fhEVM confidential tokens used by Registerwerk.
 *
 * Deploys either a plain {ConfidentialERC20} (ERC-7984) or a
 * {ConfidentialERC3643} regulated security token. The factory mirrors the
 * {AssetTokenFactory} contract used for the non-confidential variants so that
 * the backend {ConfidentialErc20Service} / {ConfidentialErc3643Service} can
 * reuse the same event-parsing logic.
 *
 * @dev {fhevmInfra} holds the three FHEVM host-contract addresses (ACL, FHEVMExecutor
 * and KMSVerifier) for whichever network this factory instance is deployed on. They are
 * owner-settable, not hardcoded, so a changed or new deployment of Zama's
 * infrastructure needs no contract change. Deploy this factory once per target
 * chain (script/DeployConfidentialFactory.s.sol takes the addresses from Zama's
 * `ZamaConfig`); {setFhevmInfra} changes them later.
 */
contract EwpgConfidentialFactory is Ownable2Step {
    enum TokenType { CONFIDENTIAL_ERC20, CONFIDENTIAL_ERC3643 }

    EwpgConfidentialBase.FhevmInfra public fhevmInfra;

    event ConfidentialTokenDeployed(
        bytes32 indexed assetId,
        uint8   indexed tokenType,
        address indexed tokenAddress
    );

    event FhevmInfraUpdated(address aclAddress, address coprocessorAddress, address kmsVerifierAddress);

    error FhevmInfraNotConfigured();

    constructor(EwpgConfidentialBase.FhevmInfra memory _infra, address _owner) Ownable(_owner) {
        fhevmInfra = _infra;
    }

    function setFhevmInfra(EwpgConfidentialBase.FhevmInfra calldata _infra) external onlyOwner {
        fhevmInfra = _infra;
        emit FhevmInfraUpdated(_infra.aclAddress, _infra.coprocessorAddress, _infra.kmsVerifierAddress);
    }

    /**
     * @notice Deploys a confidential ERC-20 (ERC-7984) token for `assetId`.
     * @param assetId         Registerwerk asset UUID encoded as bytes32 (also CREATE2 salt).
     * @param name_           Token name.
     * @param symbol_         Token symbol.
     * @param initialViewers  Addresses granted decrypt rights on every holder's balance from
     *                        deployment — typically the registry operator's and an auditor's
     *                        viewer wallets (see {EwpgConfidentialBase}'s viewer model).
     *                        Passed at construction so no separate post-deploy `addViewer`
     *                        transaction is needed before the first mint is reconcilable.
     */
    function deployConfidentialErc20(
        bytes32 assetId,
        string calldata name_,
        string calldata symbol_,
        address[] calldata initialViewers
    ) external onlyOwner returns (address token) {
        _requireFhevmInfraConfigured();
        bytes memory bytecode = abi.encodePacked(
            type(ConfidentialERC20).creationCode,
            abi.encode(assetId, name_, symbol_, fhevmInfra, initialViewers, msg.sender)
        );
        bytes32 salt = assetId;
        assembly {
            token := create2(0, add(bytecode, 0x20), mload(bytecode), salt)
            if iszero(token) { revert(0, 0) }
        }
        emit ConfidentialTokenDeployed(assetId, uint8(TokenType.CONFIDENTIAL_ERC20), token);
    }

    /**
     * @notice Deploys a confidential ERC-3643 security token for `assetId`.
     * @param assetId          Registerwerk asset UUID (CREATE2 salt).
     * @param name_            Token name.
     * @param symbol_          Token symbol.
     * @param initialViewers   Addresses granted decrypt rights on every holder's balance from
     *                         deployment — the registry operator/auditor plus, typically, the
     *                         issuer's own bound wallet for issuer-facing visibility.
     * @param identityRegistry Address of the T-REX IdentityRegistry to use — must NOT be the
     *                         zero address; a confidential security token with no identity
     *                         registry enforces no KYC gate at all. Further transfer rules are
     *                         installed afterwards as ERC-7984 hook modules ({installModule}).
     */
    function deployConfidentialErc3643(
        bytes32 assetId,
        string calldata name_,
        string calldata symbol_,
        address[] calldata initialViewers,
        address identityRegistry
    ) external onlyOwner returns (address token) {
        _requireFhevmInfraConfigured();
        require(identityRegistry != address(0), "EwpgConfidentialFactory: identityRegistry required");
        bytes memory bytecode = abi.encodePacked(
            type(ConfidentialERC3643).creationCode,
            abi.encode(
                assetId, name_, symbol_, fhevmInfra, initialViewers,
                identityRegistry, msg.sender
            )
        );
        bytes32 salt = assetId;
        assembly {
            token := create2(0, add(bytecode, 0x20), mload(bytecode), salt)
            if iszero(token) { revert(0, 0) }
        }
        emit ConfidentialTokenDeployed(assetId, uint8(TokenType.CONFIDENTIAL_ERC3643), token);
    }

    function _requireFhevmInfraConfigured() internal view {
        if (
            fhevmInfra.aclAddress == address(0) || fhevmInfra.coprocessorAddress == address(0)
                || fhevmInfra.kmsVerifierAddress == address(0)
        ) {
            revert FhevmInfraNotConfigured();
        }
    }
}
