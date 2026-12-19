---
title: Registry smart account
---

# Registry smart account (hybrid ECDSA + post-quantum)

On an EVM chain an operator wallet is normally one secp256k1 key, and whoever breaks or steals that key owns every
role the wallet holds. A **registry smart account** is a contract that holds those roles instead and accepts an
operation only when **two** keys signed it: a secp256k1 key and an SLH-DSA-SHA2-128s key (FIPS 205, hash-based).
Forging an operation takes both, so it stays safe as long as either scheme does. The account's address never changes
when its keys or the verification scheme do. A third, offline **recovery key** can replace the two after a delay.

!!! warning "Before you use it"
    - **Set a recovery key.** Both keys sign everything, so without one, losing either of them locks the account and
      every role it holds for good. See [recovery](#recovery).
    - The SLH-DSA verifier contract (`contracts/src/crypto/SlhDsaSha2128s.sol`) is Registerwerk's own code. It is
      tested against NIST and Bouncy Castle vectors, and **no third party has audited it**.
    - Each operation costs about 0.8 million gas more than the same call from an ordinary wallet.
    - There is no screen for it in the operator portal yet; attaching and rotating are API calls.

## What it needs

| Requirement | Why |
|---|---|
| A PKCS#11 3.2 token or GCP Cloud KMS | The SLH-DSA key is never held in software. AWS KMS has no SLH-DSA, and no key can be exported from the account's wallet. |
| A secp256k1 key in the same kind of custody | The first signer. Use a new key, not the one that held the roles before. |
| An ordinary wallet as `GAS_PAYER` of the chain | It sends the account's operations and pays their gas. It holds no authority over them. |
| `SLH_DSA_VERIFIER_<CHAIN>_<NETWORK>` | The only verifier an attached account may name. A verifier that accepts anything would make the second signature worthless, so it is configuration, not something read from the chain. |

For the two custodies see [PKCS#11 keys](pkcs11-signing-keys.md), [cloud KMS keys](kms-signing-keys.md),
[HSM-backed wallets](hsm-wallets.md) and [cloud-KMS signer](kms-signer.md).

## Setting one up

1. Create both keys in the token or the KMS. Note the secp256k1 address and the 32-byte SLH-DSA public key. Create the
   [recovery key](#the-recovery-key) somewhere else.
2. Deploy the account (and a verifier, unless the chain has one already):

    ```bash
    cd contracts
    REGISTRY_WALLET_PRIVATE_KEY=… REGISTRY_ACCOUNT_ECDSA_SIGNER=0x… REGISTRY_ACCOUNT_PQ_PUBLIC_KEY=0x… \
    REGISTRY_ACCOUNT_RECOVERY_PQ_PUBLIC_KEY=0x… REGISTRY_ACCOUNT_RECOVERY_DELAY=604800 \
      forge script script/DeployRegistryAccount.s.sol --rpc-url "$RPC_URL" --broadcast
    ```

    The delay is in seconds, between 1 and 180 days; the default is 7 days. The script also deploys the account's
    `RegistryClaimIssuer`.

3. Set `SLH_DSA_VERIFIER_<CHAIN>_<NETWORK>` to the verifier and restart the backend.
4. Set an ordinary wallet as the chain's `GAS_PAYER`, then attach the account
   (`POST /api/v1/admin/wallets/attach-smart-account`, step-up and a second approver):

    ```json
    { "name": "registry-account", "chainConfigId": "…", "address": "0x…", "custodyType": "PKCS11",
      "ecdsaKeyReference": "…", "ecdsaAddress": "0x…", "pqKeyReference": "pkcs11:…", "pqPublicKey": "0x…",
      "recoveryPublicKey": "0x…" }
    ```

    The backend checks on chain that the account lists exactly these two signers behind the configured verifier,
    requires both and accepts a signature made with them, that its recovery key is the one you declare (none, if you
    declare none) and that no recovery is proposed. It then sends one empty operation, which the account records
    (`hasRunSignedExecution`).

5. Move the roles of the existing contracts to the account, with the key that holds them today:

    ```bash
    REGISTRY_WALLET_PRIVATE_KEY=… REGISTRY_ACCOUNT=0x… HANDOVER_CONTRACTS=0x…,0x… RENOUNCE=false \
      forge script script/HandOverToRegistryAccount.s.sol --rpc-url "$RPC_URL" --broadcast
    ```

    It refuses an account that never ran an operation. Run it with `RENOUNCE=false` first, check that the account can
    act, and only then renounce the old key's roles. It prints the `accept…` calls a two-step transfer still needs.
    Not covered: the token factory's registry wallet, which is fixed at its deployment, and the keys of ONCHAINID
    identities created earlier.

6. Give the account its roles with `PUT /api/v1/admin/wallet-defaults/{chainId}`, **one role per request**:
   `TOKEN_ADMIN`, `TOKEN_AGENT`, `CLAIM_ISSUER` or `ECOSYSTEM_OPERATOR`. It cannot deploy contracts, sign vouchers or
   pay gas. Moving `TOKEN_ADMIN` or `TOKEN_AGENT` away from the deployer needs
   `REGISTERWERK_WALLET_REGISTRY_ROLES_MAY_DIFFER=true` (see [wallet keys and roles](wallet-keys-and-roles.md#roles)).
   Contracts deployed afterwards are owned by the deployer until they are handed over too.

## What changes in operation

- A transaction of the account is a transaction **of the gas payer** to the account (`executeSigned`). The calls it
  carries run with the account as `msg.sender`. If one fails, all fail and the transaction is refused before anything
  is broadcast.
- The signature names the gas payer, so nobody else who sees it can submit it. It expires after
  `REGISTERWERK_SMART_ACCOUNT_EXECUTION_VALIDITY` (default 24 hours).
- **Claims** need the chain's `ClaimIssuer` setting to point at the account's `RegistryClaimIssuer`. The account does
  not sign each claim: the issuer records it, and the same transaction adds it to the holder's identity. T-REX and the
  permission oracle ask the issuer as before. Trust it for its topics in the trusted-issuer registries first. Claims
  issued earlier by an ECDSA `ClaimIssuer` stay valid there until revoked.
- **Public bundlers** do not carry the account's UserOperations: ERC-7562 caps verification gas below what an SLH-DSA
  check costs. The backend does not use them.

## Rotating the keys

`POST /api/v1/admin/wallets/{id}/rotate-account-keys` (step-up and a second approver) with `custodyType`,
`ecdsaKeyReference`, `ecdsaAddress`, `pqKeyReference` and `pqPublicKey`. The current keys sign the change, each new key
proves it can sign, and the call returns once the change is mined. The address and every role stay. Either key can be
kept by naming it again. A newly configured verifier is taken into use by the next rotation.

Should the backend fail to record the new keys after the chain accepted them, attach the account again under a new
wallet name with the new keys and move the roles to that wallet.

## Recovery

Every operation needs both keys. The recovery key exists for the day one of them, or both, is gone: it can propose new
keys, which take over after the account's delay.

``` text
propose (recovery key) ── delay ──▶ execute (anyone) ──▶ the account requires the new keys
                          └─ cancel (both current keys)
```

!!! danger "What the recovery key can do"
    Whoever holds it takes the account over, unless somebody cancels within the delay, and cancelling takes both
    current keys. Keep it offline, apart from both keys and from the people who run the backend. Act on the alert
    `SmartAccountRecoveryProposed`.

### The recovery key

An SLH-DSA-SHA2-128s key that the backend never sees. OpenSSL 3.5 or newer creates and uses it; do this on a machine
that stays offline and keep the file (and its passphrase) like the root of the register:

```bash
openssl genpkey -algorithm SLH-DSA-SHA2-128s -aes-256-cbc -out recovery.pem
openssl pkey -in recovery.pem -pubout -outform DER | tail -c 32 | xxd -p -c 32   # the public key, without 0x
```

To sign a digest that the backend hands you:

```bash
echo 0x<digest> | xxd -r -p > digest.bin
openssl pkeyutl -sign -inkey recovery.pem -in digest.bin -out signature.bin
xxd -p signature.bin | tr -d '\n'                                                  # 7856 bytes, hexadecimal
```

### Recovering

All under `/api/v1/admin/wallets/{id}/recovery`. New keys are named like at rotation (`custodyType`,
`ecdsaKeyReference`, `ecdsaAddress`, `pqKeyReference`, `pqPublicKey`); the current keys are not needed.

| Step | Call | Protection |
|---|---|---|
| Get the digest | `POST /recovery/digest` with the new keys | none, it changes nothing |
| Sign it offline | `openssl pkeyutl -sign …` | the recovery key |
| Propose | `POST /recovery/propose` `{"keys": {…}, "signature": "0x…"}` | step-up, second approver |
| Wait | the account's delay | |
| Execute | `POST /recovery/execute` with the same keys | step-up, second approver |

The address, the roles and the recovery key stay. A new proposal replaces the previous one and starts the delay again.
Rotating the keys, or changing the recovery key, drops a pending proposal. The proposal and execution are ordinary
transactions of the gas payer; if the backend itself is gone, anyone can send them
(`cast send <account> "proposeRecovery(bytes[],bytes[],bytes)" …`).

`GET /recovery` shows the recovery key, the delay and any proposal.

### Refusing a proposal

`POST /recovery/cancel` (step-up) sends the account's refusal, signed by both current keys. Whoever proposed it still
has the recovery key: replace that key next.

### Setting, replacing or removing the recovery key

The account does this itself, so it takes both current keys. A new key first proves that somebody holds it:

1. `POST /recovery/key/digest` `{"recoveryPublicKey": "0x…", "delaySeconds": 604800}`
2. Sign the digest with the **new** recovery key, offline.
3. `POST /recovery/key` with the same two fields and `"signature"` (step-up, second approver).

To remove it: `{"recoveryPublicKey": "", "delaySeconds": 0}`.

Test the recovery key now and then: get a digest for the keys the account already has, sign, propose, cancel.

### What watches it

Every `REGISTERWERK_SMART_ACCOUNT_RECOVERY_WATCH_INTERVAL` (default 5 minutes) the backend reads each smart account.
A proposal, and a recovery key other than the recorded one, raise an alert (`monitoring/alerts/crypto.yml`) and an
audit entry. The alert needs your monitoring stack: without it, only the log and the audit trail say so.

## If secp256k1 or SLH-DSA is declared broken

The [emergency switch](algorithm-break-playbook.md) asks the account for its post-quantum key only:

| Declared `BROKEN` | The account |
|---|---|
| `ecdsa-secp256k1` | Keeps working. The secp256k1 signature of the gas payer on the transaction carries no authority. Repricing a stuck transaction does need a break-glass window. |
| `slh-dsa-sha2-128s` | Refuses, unless a break-glass window is open. Rotate to another verifier once one exists. The recovery key uses this scheme too: replace it at the same time. |
