// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

import "forge-std/Test.sol";
import {Execution} from "@openzeppelin/contracts/interfaces/draft-IERC7579.sol";
import {IEntryPoint as OzIEntryPoint} from "@openzeppelin/contracts/interfaces/IERC4337.sol";
import {EntryPoint} from "@account-abstraction/contracts/core/EntryPoint.sol";
import {PackedUserOperation} from "@account-abstraction/contracts/interfaces/PackedUserOperation.sol";
import {RegistryAccount} from "../../src/accounts/RegistryAccount.sol";
import {OrgRegistry} from "../../src/ecosystem/OrgRegistry.sol";
import {EwpgERC20} from "../../src/tokens/EwpgERC20.sol";
import {EwpgCompliance} from "../../src/compliance/EwpgCompliance.sol";
import {HandOverToRegistryAccount} from "../../script/HandOverToRegistryAccount.s.sol";
import {MockERC7913Verifier} from "../crypto/mocks/MockERC7913Verifier.sol";

/// @notice The authority of the single registry key moving to a `RegistryAccount`.
contract HandOverToRegistryAccountTest is Test {
    uint256 constant REGISTRY_PK = 0xA11CE;
    uint256 constant ECDSA_PK = 0xEC;
    bytes32 constant PQ_KEY = keccak256("pq-key");
    bytes32 constant OPERATOR_ROLE = keccak256("OPERATOR_ROLE");

    EntryPoint ep;
    MockERC7913Verifier verifier;
    RegistryAccount account;
    HandOverToRegistryAccount script;
    OrgRegistry orgs;
    EwpgERC20 token;
    address registry;
    address bundler = address(0xB0D1E5);

    function setUp() public {
        registry = vm.addr(REGISTRY_PK);
        ep = new EntryPoint();
        verifier = new MockERC7913Verifier();
        bytes[] memory signers = new bytes[](2);
        signers[0] = abi.encodePacked(vm.addr(ECDSA_PK));
        signers[1] = abi.encodePacked(address(verifier), PQ_KEY);
        account = new RegistryAccount(OzIEntryPoint(address(ep)), signers, "", 0);
        script = new HandOverToRegistryAccount();
        orgs = new OrgRegistry(registry);
        token = new EwpgERC20("T", "T", registry, "asset-1");
    }

    function _targets() internal view returns (address[] memory targets) {
        targets = new address[](2);
        targets[0] = address(orgs);
        targets[1] = address(token);
    }

    /// Sends a batch from the account, signed by both signers.
    function _execute(Execution[] memory calls) internal {
        PackedUserOperation memory op;
        op.sender = address(account);
        op.nonce = ep.getNonce(address(account), 0);
        op.callData = abi.encodeCall(account.execute, (bytes32(bytes1(0x01)), abi.encode(calls)));
        op.accountGasLimits = bytes32((uint256(1_000_000) << 128) | 2_000_000);
        bytes32 hash = ep.getUserOpHash(op);
        (uint8 v, bytes32 r, bytes32 s) = vm.sign(ECDSA_PK, hash);
        bytes[] memory signers = new bytes[](2);
        signers[0] = abi.encodePacked(vm.addr(ECDSA_PK));
        signers[1] = abi.encodePacked(address(verifier), PQ_KEY);
        bytes[] memory signatures = new bytes[](2);
        signatures[0] = abi.encodePacked(r, s, v);
        signatures[1] = abi.encodePacked(keccak256(abi.encode(abi.encodePacked(PQ_KEY), hash)));
        op.signature = abi.encode(signers, signatures);
        PackedUserOperation[] memory ops = new PackedUserOperation[](1);
        ops[0] = op;
        vm.prank(bundler, bundler);
        ep.handleOps(ops, payable(bundler));
    }

    function test_refusesAnAccountThatNeverActed() public {
        vm.expectRevert(
            abi.encodeWithSelector(
                HandOverToRegistryAccount.AccountCannotBeProven.selector,
                "attach it in the operator API (or send one operation from it) first"
            )
        );
        script.handOver(REGISTRY_PK, address(account), _targets(), false);
        assertEq(token.owner(), registry);
    }

    function test_movesRolesOwnershipAndRegistry_andTheAccountCanUseThem() public {
        _execute(new Execution[](0));
        script.handOver(REGISTRY_PK, address(account), _targets(), true);

        assertTrue(orgs.hasRole(OPERATOR_ROLE, address(account)));
        assertTrue(orgs.hasRole(bytes32(0), address(account)));
        assertFalse(orgs.hasRole(OPERATOR_ROLE, registry), "renounced");
        assertFalse(orgs.hasRole(bytes32(0), registry), "renounced");
        assertEq(token.owner(), address(account));
        assertEq(token.pendingRegistry(), address(account));

        Execution[] memory calls = new Execution[](2);
        calls[0] = Execution(address(token), 0, abi.encodeCall(EwpgCompliance.acceptRegistry, ()));
        calls[1] = Execution(address(token), 0, abi.encodeCall(EwpgCompliance.pause, ()));
        _execute(calls);
        assertEq(token.registry(), address(account));
        assertTrue(token.isPaused());

        vm.prank(registry);
        vm.expectRevert(bytes("EwpgCompliance: caller is not registry"));
        token.unpause();
    }

    /// The backend drives the account with signed executions; one of them proves it as well.
    function test_aSignedExecutionProvesTheAccountToo() public {
        Execution[] memory calls = new Execution[](1);
        calls[0] = Execution(address(account), 0, "");
        bytes memory batch = abi.encode(calls);
        uint48 until = uint48(block.timestamp);
        bytes32 hash = account.executionDigest(bundler, batch, 1, until);
        (uint8 v, bytes32 r, bytes32 s) = vm.sign(ECDSA_PK, hash);
        bytes[] memory signers = new bytes[](2);
        signers[0] = abi.encodePacked(vm.addr(ECDSA_PK));
        signers[1] = abi.encodePacked(address(verifier), PQ_KEY);
        bytes[] memory signatures = new bytes[](2);
        signatures[0] = abi.encodePacked(r, s, v);
        signatures[1] = abi.encodePacked(keccak256(abi.encode(abi.encodePacked(PQ_KEY), hash)));
        vm.prank(bundler);
        account.executeSigned(batch, 1, until, abi.encode(signers, signatures));

        script.handOver(REGISTRY_PK, address(account), _targets(), false);
        assertEq(token.owner(), address(account));
    }

    function test_refusesAContractTheKeyHoldsNothingOn() public {
        _execute(new Execution[](0));
        EwpgERC20 foreign = new EwpgERC20("F", "F", address(0xF0), "asset-2");
        address[] memory targets = new address[](1);
        targets[0] = address(foreign);
        vm.expectRevert(abi.encodeWithSelector(HandOverToRegistryAccount.NothingHeld.selector, address(foreign)));
        script.handOver(REGISTRY_PK, address(account), targets, false);
    }
}
