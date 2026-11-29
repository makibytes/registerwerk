//! The token wired to the registry allowlist and compliance contract, as the backend deploys them.
extern crate std;

use registerwerk_compliance::{RegistryCompliance, RegistryComplianceClient};
use registerwerk_identity_allowlist::{IdentityAllowlist, IdentityAllowlistClient};
use soroban_sdk::{testutils::Address as _, Address, Env, MuxedAddress, String};

use crate::{RegistryRwaToken, RegistryRwaTokenClient};

struct Suite<'a> {
    registry: Address,
    token: RegistryRwaTokenClient<'a>,
    allowlist: IdentityAllowlistClient<'a>,
}

fn suite(e: &Env) -> Suite<'_> {
    let registry = Address::generate(e);
    let compliance = e.register(RegistryCompliance, (&registry,));
    let allowlist = e.register(IdentityAllowlist, (&registry,));
    let token = e.register(
        RegistryRwaToken,
        (
            String::from_str(e, "Bond 2030"),
            String::from_str(e, "DE000A"),
            &registry,
            &compliance,
            &allowlist,
        ),
    );
    e.mock_all_auths();
    RegistryComplianceClient::new(e, &compliance).bind_token(&token, &registry);
    Suite {
        registry: registry.clone(),
        token: RegistryRwaTokenClient::new(e, &token),
        allowlist: IdentityAllowlistClient::new(e, &allowlist),
    }
}

fn holder(e: &Env, s: &Suite) -> Address {
    let account = Address::generate(e);
    s.allowlist.allow(&account, &s.registry);
    account
}

fn send(s: &Suite, from: &Address, to: &Address, amount: i128) -> bool {
    s.token
        .try_transfer(from, MuxedAddress::from(to.clone()), &amount)
        .is_ok()
}

#[test]
fn counts_whole_units() {
    let e = Env::default();
    assert_eq!(suite(&e).token.decimals(), 0);
}

#[test]
fn only_allowlisted_accounts_receive_units() {
    let e = Env::default();
    let s = suite(&e);
    let alice = holder(&e, &s);
    let stranger = Address::generate(&e);

    assert!(s.token.try_mint(&stranger, &10, &s.registry).is_err());
    s.token.mint(&alice, &100, &s.registry);
    assert!(!send(&s, &alice, &stranger, 1));

    let bob = holder(&e, &s);
    assert!(send(&s, &alice, &bob, 40));
    assert_eq!(
        (
            s.token.balance(&alice),
            s.token.balance(&bob),
            s.token.total_supply()
        ),
        (60, 40, 100)
    );

    s.allowlist.disallow(&bob, &s.registry);
    assert!(!send(&s, &alice, &bob, 1));
}

#[test]
fn freezes_and_pause_stop_transfers_but_not_registry_corrections() {
    let e = Env::default();
    let s = suite(&e);
    let (alice, bob) = (holder(&e, &s), holder(&e, &s));
    s.token.mint(&alice, &100, &s.registry);

    s.token.freeze_partial_tokens(&alice, &90, &s.registry);
    assert!(!send(&s, &alice, &bob, 11));
    assert!(send(&s, &alice, &bob, 10));
    s.token.unfreeze_partial_tokens(&alice, &90, &s.registry);

    s.token.set_address_frozen(&alice, &true, &s.registry);
    assert!(!send(&s, &alice, &bob, 1));
    s.token.forced_transfer(&alice, &bob, &30, &s.registry);
    s.token.burn(&alice, &10, &s.registry);
    assert_eq!((s.token.balance(&alice), s.token.balance(&bob)), (50, 40));
    s.token.set_address_frozen(&alice, &false, &s.registry);

    s.token.pause(&s.registry);
    assert!(!send(&s, &alice, &bob, 1));
    s.token.unpause(&s.registry);
    assert!(send(&s, &alice, &bob, 1));
}

#[test]
fn only_the_registry_manages() {
    let e = Env::default();
    let s = suite(&e);
    let alice = holder(&e, &s);
    let outsider = Address::generate(&e);

    assert!(s.token.try_mint(&alice, &1, &outsider).is_err());
    assert!(s
        .token
        .try_forced_transfer(&alice, &outsider, &1, &outsider)
        .is_err());
    assert!(s.allowlist.try_allow(&outsider, &outsider).is_err());
}

#[test]
fn muxed_destinations_are_refused() {
    let e = Env::default();
    let s = suite(&e);
    let alice = holder(&e, &s);
    s.token.mint(&alice, &5, &s.registry);
    let muxed = MuxedAddress::from_str(
        &e,
        "MA7QYNF7SOWQ3GLR2BGMZEHXAVIRZA4KVWLTJJFC7MGXUA74P7UJUAAAAAAAAAABUTGI4",
    );
    s.allowlist.allow(&muxed.address(), &s.registry);

    assert!(s.token.try_transfer(&alice, &muxed, &1).is_err());
    // The same transfer to the plain account works: only the muxed ID is refused.
    assert!(send(&s, &alice, &muxed.address(), 1));
}

#[test]
fn recovery_goes_only_to_the_named_target() {
    let e = Env::default();
    let s = suite(&e);
    let (lost, replacement, other) = (holder(&e, &s), holder(&e, &s), holder(&e, &s));
    s.token.mint(&lost, &7, &s.registry);
    s.allowlist
        .set_recovery_target(&lost, &replacement, &s.registry);

    assert!(s
        .token
        .try_recover_balance(&lost, &other, &s.registry)
        .is_err());
    assert!(s.token.recover_balance(&lost, &replacement, &s.registry));
    assert_eq!(
        (s.token.balance(&lost), s.token.balance(&replacement)),
        (0, 7)
    );
}
