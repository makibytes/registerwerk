//! Registerwerk's security token on Stellar: OpenZeppelin's RWA token (identity verification, compliance
//! hooks, address and partial freezes, forced transfers, recovery, pause) with 0 decimals, because the
//! register counts whole units. The contract surface follows OpenZeppelin's RWA example (MIT).
//!
//! The registry is the admin (pause) and holds the "manager" role (issuance, corrections, freezes, wiring).
#![no_std]

use soroban_sdk::{
    contract, contractimpl, panic_with_error, symbol_short, Address, Env, MuxedAddress, String,
    Symbol, Vec,
};
use stellar_access::access_control::{self as access_control, AccessControl};
use stellar_contract_utils::pausable::{self as pausable, Pausable};
use stellar_macros::{only_admin, only_role};
use stellar_tokens::{
    fungible::{
        total_supply::{FungibleTotalSupply, TotalSupply},
        Base, Compose, FungibleToken,
    },
    rwa::{RWAError, RWAToken, RWA},
};

const MANAGER_ROLE: Symbol = symbol_short!("manager");

/// The register counts whole units.
const DECIMALS: u32 = 0;

#[contract]
pub struct RegistryRwaToken;

#[contractimpl]
impl RegistryRwaToken {
    pub fn __constructor(
        e: &Env,
        name: String,
        symbol: String,
        registry: Address,
        compliance: Address,
        identity_verifier: Address,
    ) {
        Base::set_metadata(e, DECIMALS, name, symbol);
        access_control::set_admin(e, &registry);
        access_control::grant_role_no_auth(e, &registry, &MANAGER_ROLE, &registry);
        RWA::set_compliance(e, &compliance);
        RWA::set_identity_verifier(e, &identity_verifier);
    }
}

#[cfg(test)]
mod test;

#[contractimpl(contracttrait)]
impl Pausable for RegistryRwaToken {
    #[only_admin]
    fn pause(e: &Env, _caller: Address) {
        pausable::pause(e);
    }

    #[only_admin]
    fn unpause(e: &Env, _caller: Address) {
        pausable::unpause(e);
    }
}

#[contractimpl(contracttrait)]
impl FungibleToken for RegistryRwaToken {
    type ContractType = Compose<(RWA, TotalSupply)>;

    /// Muxed destinations are refused: the register has to see the holder, and a muxed ID would put
    /// off-chain sub-accounts behind one verified address.
    fn transfer(e: &Env, from: Address, to: MuxedAddress, amount: i128) {
        if to.id().is_some() {
            panic_with_error!(e, RWAError::IdentityVerificationFailed);
        }
        RWA::transfer(e, &from, &to, amount);
    }
}

#[contractimpl(contracttrait)]
impl FungibleTotalSupply for RegistryRwaToken {}

#[contractimpl(contracttrait)]
impl RWAToken for RegistryRwaToken {
    #[only_role(operator, "manager")]
    fn forced_transfer(e: &Env, from: Address, to: Address, amount: i128, operator: Address) {
        RWA::forced_transfer(e, &from, &to, amount);
    }

    #[only_role(operator, "manager")]
    fn mint(e: &Env, to: Address, amount: i128, operator: Address) {
        <Self as FungibleToken>::ContractType::mint(e, &to, amount);
    }

    #[only_role(operator, "manager")]
    fn burn(e: &Env, user_address: Address, amount: i128, operator: Address) {
        RWA::burn(e, &user_address, amount);
    }

    #[only_role(operator, "manager")]
    fn recover_balance(
        e: &Env,
        old_account: Address,
        new_account: Address,
        operator: Address,
    ) -> bool {
        RWA::recover_balance(e, &old_account, &new_account)
    }

    #[only_role(operator, "manager")]
    fn set_address_frozen(e: &Env, user_address: Address, freeze: bool, operator: Address) {
        RWA::set_address_frozen(e, &user_address, freeze);
    }

    #[only_role(operator, "manager")]
    fn freeze_partial_tokens(e: &Env, user_address: Address, amount: i128, operator: Address) {
        RWA::freeze_partial_tokens(e, &user_address, amount);
    }

    #[only_role(operator, "manager")]
    fn unfreeze_partial_tokens(e: &Env, user_address: Address, amount: i128, operator: Address) {
        RWA::unfreeze_partial_tokens(e, &user_address, amount);
    }

    #[only_role(operator, "manager")]
    fn batch_forced_transfer(
        e: &Env,
        from_list: Vec<Address>,
        to_list: Vec<Address>,
        amounts: Vec<i128>,
        operator: Address,
    ) {
        RWA::batch_forced_transfer(e, &from_list, &to_list, &amounts);
    }

    #[only_role(operator, "manager")]
    fn batch_mint(e: &Env, to_list: Vec<Address>, amounts: Vec<i128>, operator: Address) {
        <Self as FungibleToken>::ContractType::batch_mint(e, &to_list, &amounts);
    }

    #[only_role(operator, "manager")]
    fn batch_burn(e: &Env, user_addresses: Vec<Address>, amounts: Vec<i128>, operator: Address) {
        RWA::batch_burn(e, &user_addresses, &amounts);
    }

    #[only_role(operator, "manager")]
    fn batch_set_address_frozen(
        e: &Env,
        user_addresses: Vec<Address>,
        freeze_list: Vec<bool>,
        operator: Address,
    ) {
        RWA::batch_set_address_frozen(e, &user_addresses, &freeze_list);
    }

    #[only_role(operator, "manager")]
    fn batch_freeze_partial_tokens(
        e: &Env,
        user_addresses: Vec<Address>,
        amounts: Vec<i128>,
        operator: Address,
    ) {
        RWA::batch_freeze_partial_tokens(e, &user_addresses, &amounts);
    }

    #[only_role(operator, "manager")]
    fn batch_unfreeze_partial_tokens(
        e: &Env,
        user_addresses: Vec<Address>,
        amounts: Vec<i128>,
        operator: Address,
    ) {
        RWA::batch_unfreeze_partial_tokens(e, &user_addresses, &amounts);
    }

    #[only_role(operator, "manager")]
    fn set_compliance(e: &Env, compliance: Address, operator: Address) {
        RWA::set_compliance(e, &compliance);
    }

    #[only_role(operator, "manager")]
    fn set_identity_verifier(e: &Env, identity_verifier: Address, operator: Address) {
        RWA::set_identity_verifier(e, &identity_verifier);
    }
}

#[contractimpl(contracttrait)]
impl AccessControl for RegistryRwaToken {}
