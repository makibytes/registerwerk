// EwpgERC20 — fungible eWpG security token on Starknet.
//
// The ERC-20 itself is OpenZeppelin's component (Cairo Contracts 4.0), with 0 decimals: the
// register counts whole units. Mirrors contracts/src/tokens/EwpgERC20.sol on top of it
// (registry-controlled whitelist, address freeze, global pause, supply cap, forced regulatory
// operations, two-step registry handover).
// The compliance checks run in the component's before_update hook, so every balance change passes
// them;
// the registry's forced operations are the only exemption. Constructor: (name, symbol: ByteArray,
// registry).
//
// Admin powers (all only_registry):
//   - mint / burn            : issuance / cancellation
//   - pause / unpause        : MiCAR Art. 36, 84 — suspend all transfers
//   - freeze_address         : AWG §17, GwG §40 — block sanctioned/AML wallets
//   - forced_transfer        : eWpG §24 Berichtigung — BaFin/court-ordered transfer
//   - force_burn             : eWpG §26 Einziehung — compulsory cancellation
//   - set_supply_cap         : MiCAR Art. 46 — regulatory issuance ceiling
//   - transfer_registry / accept_registry : key rotation without losing control

use starknet::ContractAddress;

#[derive(Drop, starknet::Event)]
pub struct Whitelisted {
    #[key]
    pub account: ContractAddress,
}

#[derive(Drop, starknet::Event)]
pub struct RemovedFromWhitelist {
    #[key]
    pub account: ContractAddress,
}

#[derive(Drop, starknet::Event)]
pub struct Paused {
    pub by: ContractAddress,
}

#[derive(Drop, starknet::Event)]
pub struct Unpaused {
    pub by: ContractAddress,
}

#[derive(Drop, starknet::Event)]
pub struct AddressFrozen {
    #[key]
    pub account: ContractAddress,
    pub reason: felt252,
}

#[derive(Drop, starknet::Event)]
pub struct AddressUnfrozen {
    #[key]
    pub account: ContractAddress,
}

#[derive(Drop, starknet::Event)]
pub struct SupplyCapUpdated {
    pub old_cap: u256,
    pub new_cap: u256,
}

#[derive(Drop, starknet::Event)]
pub struct ForcedTransfer {
    #[key]
    pub from: ContractAddress,
    #[key]
    pub to: ContractAddress,
    pub value: u256,
    pub legal_basis: felt252,
}

#[derive(Drop, starknet::Event)]
pub struct ForcedApprove {
    #[key]
    pub owner: ContractAddress,
    #[key]
    pub spender: ContractAddress,
    pub value: u256,
    pub legal_basis: felt252,
}

#[derive(Drop, starknet::Event)]
pub struct ForceBurned {
    #[key]
    pub from: ContractAddress,
    pub value: u256,
    pub legal_basis: felt252,
}

#[derive(Drop, starknet::Event)]
pub struct RegistryTransferStarted {
    #[key]
    pub current_registry: ContractAddress,
    #[key]
    pub pending_registry: ContractAddress,
}

#[derive(Drop, starknet::Event)]
pub struct RegistryTransferred {
    #[key]
    pub previous_registry: ContractAddress,
    #[key]
    pub new_registry: ContractAddress,
}

#[starknet::contract]
pub mod EwpgERC20 {
    use core::num::traits::Zero;
    use openzeppelin_token::erc20::ERC20Component;
    use registerwerk_cairo::erc20::interface::IEwpgERC20Admin;
    use starknet::storage::{
        Map, StorageMapReadAccess, StorageMapWriteAccess, StoragePointerReadAccess,
        StoragePointerWriteAccess,
    };
    use starknet::{ContractAddress, get_caller_address};
    use super::{
        AddressFrozen, AddressUnfrozen, ForceBurned, ForcedApprove, ForcedTransfer, Paused,
        RegistryTransferStarted, RegistryTransferred, RemovedFromWhitelist, SupplyCapUpdated,
        Unpaused, Whitelisted,
    };

    component!(path: ERC20Component, storage: erc20, event: ERC20Event);

    #[abi(embed_v0)]
    impl ERC20Impl = ERC20Component::ERC20Impl<ContractState>;
    #[abi(embed_v0)]
    impl ERC20MetadataImpl = ERC20Component::ERC20MetadataImpl<ContractState>;
    impl ERC20InternalImpl = ERC20Component::InternalImpl<ContractState>;

    /// 0 decimals: the register counts whole units.
    pub impl ERC20Config of ERC20Component::ImmutableConfig {
        const DECIMALS: u8 = 0;
    }

    #[storage]
    struct Storage {
        #[substorage(v0)]
        erc20: ERC20Component::Storage,
        // Registry authority + two-step handover
        registry: ContractAddress,
        pending_registry: ContractAddress,
        // Compliance state
        whitelisted: Map<ContractAddress, bool>,
        frozen: Map<ContractAddress, bool>,
        paused: bool,
        supply_cap: u256, // 0 = unlimited
        // Set only while a forced registry operation runs: the one exemption from the transfer
        // checks.
        forced_operation: bool,
    }

    #[event]
    #[derive(Drop, starknet::Event)]
    enum Event {
        #[flat]
        ERC20Event: ERC20Component::Event,
        Whitelisted: Whitelisted,
        RemovedFromWhitelist: RemovedFromWhitelist,
        Paused: Paused,
        Unpaused: Unpaused,
        AddressFrozen: AddressFrozen,
        AddressUnfrozen: AddressUnfrozen,
        SupplyCapUpdated: SupplyCapUpdated,
        ForcedTransfer: ForcedTransfer,
        ForcedApprove: ForcedApprove,
        ForceBurned: ForceBurned,
        RegistryTransferStarted: RegistryTransferStarted,
        RegistryTransferred: RegistryTransferred,
    }

    #[constructor]
    fn constructor(
        ref self: ContractState, name: ByteArray, symbol: ByteArray, registry: ContractAddress,
    ) {
        assert!(!registry.is_zero(), "EwpgERC20: zero registry address");
        self.erc20.initializer(name, symbol);
        self.registry.write(registry);
    }

    // ── Compliance: every balance change
    // ──────────────────────────────────────

    impl ComplianceHooks of ERC20Component::ERC20HooksTrait<ContractState> {
        fn before_update(
            ref self: ERC20Component::ComponentState<ContractState>,
            from: ContractAddress,
            recipient: ContractAddress,
            amount: u256,
        ) {
            let contract = self.get_contract();
            if contract.forced_operation.read() {
                return;
            }
            assert!(!contract.paused.read(), "EwpgERC20: transfers are paused");
            if !from.is_zero() {
                assert!(!contract.frozen.read(from), "EwpgERC20: sender is frozen");
            }
            if !recipient.is_zero() {
                assert!(!contract.frozen.read(recipient), "EwpgERC20: recipient is frozen");
                assert!(
                    contract.whitelisted.read(recipient), "EwpgERC20: recipient not whitelisted"
                );
            }
            if from.is_zero() {
                let cap = contract.supply_cap.read();
                if cap > 0_u256 {
                    assert!(
                        self.ERC20_total_supply.read() + amount <= cap,
                        "EwpgERC20: supply cap exceeded"
                    );
                }
            }
        }
    }

    // ── Registry admin surface
    // ─────────────────────────────────────────────────

    #[abi(embed_v0)]
    impl EwpgERC20AdminImpl of IEwpgERC20Admin<ContractState> {
        fn mint(ref self: ContractState, to: ContractAddress, amount: u256) {
            self.only_registry();
            self.erc20.mint(to, amount);
        }

        fn burn(ref self: ContractState, from: ContractAddress, amount: u256) {
            self.only_registry();
            self.erc20.burn(from, amount);
        }

        fn whitelist(ref self: ContractState, account: ContractAddress) {
            self.only_registry();
            assert!(!account.is_zero(), "EwpgERC20: zero address");
            self.whitelisted.write(account, true);
            self.emit(Event::Whitelisted(Whitelisted { account }));
        }

        fn remove_from_whitelist(ref self: ContractState, account: ContractAddress) {
            self.only_registry();
            self.whitelisted.write(account, false);
            self.emit(Event::RemovedFromWhitelist(RemovedFromWhitelist { account }));
        }

        fn is_whitelisted(self: @ContractState, account: ContractAddress) -> bool {
            self.whitelisted.read(account)
        }

        fn pause(ref self: ContractState) {
            self.only_registry();
            assert!(!self.paused.read(), "EwpgERC20: already paused");
            self.paused.write(true);
            self.emit(Event::Paused(Paused { by: get_caller_address() }));
        }

        fn unpause(ref self: ContractState) {
            self.only_registry();
            assert!(self.paused.read(), "EwpgERC20: not paused");
            self.paused.write(false);
            self.emit(Event::Unpaused(Unpaused { by: get_caller_address() }));
        }

        fn is_paused(self: @ContractState) -> bool {
            self.paused.read()
        }

        fn freeze_address(ref self: ContractState, account: ContractAddress, reason: felt252) {
            self.only_registry();
            assert!(!account.is_zero(), "EwpgERC20: zero address");
            self.frozen.write(account, true);
            self.emit(Event::AddressFrozen(AddressFrozen { account, reason }));
        }

        fn unfreeze_address(ref self: ContractState, account: ContractAddress) {
            self.only_registry();
            self.frozen.write(account, false);
            self.emit(Event::AddressUnfrozen(AddressUnfrozen { account }));
        }

        fn is_frozen(self: @ContractState, account: ContractAddress) -> bool {
            self.frozen.read(account)
        }

        fn set_supply_cap(ref self: ContractState, new_cap: u256) {
            self.only_registry();
            let old_cap = self.supply_cap.read();
            self.supply_cap.write(new_cap);
            self.emit(Event::SupplyCapUpdated(SupplyCapUpdated { old_cap, new_cap }));
        }

        fn supply_cap(self: @ContractState) -> u256 {
            self.supply_cap.read()
        }

        // Forced transfer — eWpG §24 Berichtigung. Bypasses whitelist, freeze, pause.
        fn forced_transfer(
            ref self: ContractState,
            from: ContractAddress,
            to: ContractAddress,
            amount: u256,
            legal_basis: felt252,
        ) {
            self.only_registry();
            self.forced_operation.write(true);
            self.erc20._transfer(from, to, amount);
            self.forced_operation.write(false);
            self
                .emit(
                    Event::ForcedTransfer(ForcedTransfer { from, to, value: amount, legal_basis }),
                );
        }

        // Forced approve — regulatory allowance override. The eventual transfer_from
        // still passes the compliance checks (whitelist/freeze/pause), matching Solidity.
        fn forced_approve(
            ref self: ContractState,
            owner: ContractAddress,
            spender: ContractAddress,
            amount: u256,
            legal_basis: felt252,
        ) {
            self.only_registry();
            self.erc20._approve(owner, spender, amount);
            self
                .emit(
                    Event::ForcedApprove(
                        ForcedApprove { owner, spender, value: amount, legal_basis },
                    ),
                );
        }

        // Force burn — eWpG §26 Einziehung. Bypasses freeze and pause.
        fn force_burn(
            ref self: ContractState, from: ContractAddress, amount: u256, legal_basis: felt252,
        ) {
            self.only_registry();
            self.forced_operation.write(true);
            self.erc20.burn(from, amount);
            self.forced_operation.write(false);
            self.emit(Event::ForceBurned(ForceBurned { from, value: amount, legal_basis }));
        }

        // ── Registry handover (two-step, see Solidity EwpgCompliance)
        // ─────────

        fn registry(self: @ContractState) -> ContractAddress {
            self.registry.read()
        }

        fn pending_registry(self: @ContractState) -> ContractAddress {
            self.pending_registry.read()
        }

        fn transfer_registry(ref self: ContractState, new_registry: ContractAddress) {
            self.only_registry();
            assert!(!new_registry.is_zero(), "EwpgERC20: zero registry address");
            self.pending_registry.write(new_registry);
            self
                .emit(
                    Event::RegistryTransferStarted(
                        RegistryTransferStarted {
                            current_registry: self.registry.read(), pending_registry: new_registry,
                        },
                    ),
                );
        }

        fn cancel_registry_transfer(ref self: ContractState) {
            self.only_registry();
            self.pending_registry.write(Zero::zero());
            self
                .emit(
                    Event::RegistryTransferStarted(
                        RegistryTransferStarted {
                            current_registry: self.registry.read(), pending_registry: Zero::zero(),
                        },
                    ),
                );
        }

        fn accept_registry(ref self: ContractState) {
            let pending = self.pending_registry.read();
            assert!(
                !pending.is_zero() && get_caller_address() == pending,
                "EwpgERC20: caller is not pending registry",
            );
            self
                .emit(
                    Event::RegistryTransferred(
                        RegistryTransferred {
                            previous_registry: self.registry.read(), new_registry: pending,
                        },
                    ),
                );
            self.registry.write(pending);
            self.pending_registry.write(Zero::zero());
        }
    }

    // ── Internal helpers
    // ──────────────────────────────────────────────────────

    #[generate_trait]
    impl InternalImpl of InternalTrait {
        fn only_registry(self: @ContractState) {
            assert!(
                get_caller_address() == self.registry.read(), "EwpgERC20: caller is not registry",
            );
        }
    }
}
