//! The RWA token's identity verifier: the registry's allowlist of verified holder addresses. Identity and
//! KYC are established off chain by the register; the chain only holds the result.
#![no_std]

use soroban_sdk::{
    contract, contracterror, contractevent, contractimpl, contracttype, panic_with_error,
    symbol_short, Address, Env, Symbol, Vec,
};
use stellar_access::access_control::{self as access_control, AccessControl};
use stellar_macros::only_role;
use stellar_tokens::rwa::{identity_verification::IdentityVerifier, RWAError};

const MANAGER_ROLE: Symbol = symbol_short!("manager");

const DAY_IN_LEDGERS: u32 = 17_280;
const ENTRY_LIFETIME: u32 = 90 * DAY_IN_LEDGERS;
const ENTRY_RENEWAL_THRESHOLD: u32 = 60 * DAY_IN_LEDGERS;

#[contracttype]
#[derive(Clone)]
enum DataKey {
    Allowed(Address),
    Recovery(Address),
}

#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
#[repr(u32)]
pub enum AllowlistError {
    /// This verifier holds an allowlist; it has no claim topics or claim issuers.
    ClaimsUnsupported = 1,
}

#[contractevent]
pub struct AccountAllowed {
    #[topic]
    pub account: Address,
}

#[contractevent]
pub struct AccountDisallowed {
    #[topic]
    pub account: Address,
}

#[contractevent]
pub struct RecoveryTargetSet {
    #[topic]
    pub old_account: Address,
    #[topic]
    pub new_account: Address,
}

fn extend(e: &Env, key: &DataKey) {
    e.storage()
        .persistent()
        .extend_ttl(key, ENTRY_RENEWAL_THRESHOLD, ENTRY_LIFETIME);
}

#[contract]
pub struct IdentityAllowlist;

#[contractimpl]
impl IdentityAllowlist {
    pub fn __constructor(e: &Env, registry: Address) {
        access_control::set_admin(e, &registry);
        access_control::grant_role_no_auth(e, &registry, &MANAGER_ROLE, &registry);
    }

    #[only_role(operator, "manager")]
    pub fn allow(e: &Env, account: Address, operator: Address) {
        let key = DataKey::Allowed(account.clone());
        e.storage().persistent().set(&key, &true);
        extend(e, &key);
        AccountAllowed { account }.publish(e);
    }

    #[only_role(operator, "manager")]
    pub fn disallow(e: &Env, account: Address, operator: Address) {
        e.storage()
            .persistent()
            .remove(&DataKey::Allowed(account.clone()));
        AccountDisallowed { account }.publish(e);
    }

    pub fn is_allowed(e: &Env, account: Address) -> bool {
        e.storage().persistent().has(&DataKey::Allowed(account))
    }

    /// Names the only address `old_account`'s balance may be recovered to.
    #[only_role(operator, "manager")]
    pub fn set_recovery_target(
        e: &Env,
        old_account: Address,
        new_account: Address,
        operator: Address,
    ) {
        let key = DataKey::Recovery(old_account.clone());
        e.storage().persistent().set(&key, &new_account);
        extend(e, &key);
        RecoveryTargetSet {
            old_account,
            new_account,
        }
        .publish(e);
    }
}

#[contractimpl(contracttrait)]
impl IdentityVerifier for IdentityAllowlist {
    fn verify_identity(e: &Env, account: &Address) {
        let key = DataKey::Allowed(account.clone());
        if !e.storage().persistent().has(&key) {
            panic_with_error!(e, RWAError::IdentityVerificationFailed);
        }
        extend(e, &key);
    }

    fn recovery_target(e: &Env, old_account: &Address) -> Option<Address> {
        e.storage()
            .persistent()
            .get(&DataKey::Recovery(old_account.clone()))
    }

    fn set_claim_topics_and_issuers(
        e: &Env,
        _claim_topics_and_issuers: Address,
        _operator: Address,
    ) {
        panic_with_error!(e, AllowlistError::ClaimsUnsupported);
    }

    fn claim_topics_and_issuers(e: &Env) -> Address {
        panic_with_error!(e, AllowlistError::ClaimsUnsupported);
    }
}

#[contractimpl(contracttrait)]
impl AccessControl for IdentityAllowlist {}
