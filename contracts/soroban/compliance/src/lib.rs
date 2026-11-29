//! The RWA token's compliance contract: OpenZeppelin's hook framework (adapted from its RWA example, MIT).
//! Without modules it allows every transfer the token's own checks allow; modules such as holding limits can
//! be added per hook.
#![no_std]

use soroban_sdk::{contract, contractimpl, symbol_short, Address, Env, Symbol, Vec};
use stellar_access::access_control::{self as access_control, AccessControl};
use stellar_macros::only_role;
use stellar_tokens::rwa::{
    compliance::{self as compliance, AccountSnapshot, Compliance, ComplianceHook, TransferKind},
    utils::token_binder::{self as binder, TokenBinder},
};

const MANAGER_ROLE: Symbol = symbol_short!("manager");

#[contract]
pub struct RegistryCompliance;

#[contractimpl]
impl RegistryCompliance {
    pub fn __constructor(e: &Env, registry: Address) {
        access_control::set_admin(e, &registry);
        access_control::grant_role_no_auth(e, &registry, &MANAGER_ROLE, &registry);
    }
}
#[contractimpl(contracttrait)]
impl TokenBinder for RegistryCompliance {
    #[only_role(operator, "manager")]
    fn bind_token(e: &Env, token: Address, operator: Address) {
        binder::bind_token(e, &token);
    }

    #[only_role(operator, "manager")]
    fn unbind_token(e: &Env, token: Address, operator: Address) {
        binder::unbind_token(e, &token);
    }
}

#[contractimpl(contracttrait)]
impl Compliance for RegistryCompliance {
    #[only_role(operator, "manager")]
    fn add_module_to(e: &Env, hook: ComplianceHook, module: Address, operator: Address) {
        compliance::storage::add_module_to(e, hook, module);
    }

    #[only_role(operator, "manager")]
    fn remove_module_from(e: &Env, hook: ComplianceHook, module: Address, operator: Address) {
        compliance::storage::remove_module_from(e, hook, module);
    }
}

#[contractimpl(contracttrait)]
impl AccessControl for RegistryCompliance {}
