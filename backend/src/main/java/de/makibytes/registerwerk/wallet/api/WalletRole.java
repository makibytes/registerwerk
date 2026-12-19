package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.chain.api.ChainConfig.ChainType;
import java.util.Arrays;
import java.util.List;

/**
 * What a signing key is for on a chain. One operator key used to hold every one of these; a default wallet is now
 * set per (chain, role), so a chain can have its deployer, its token owner, its token agent and its claim signer
 * in different custody, and a broken algorithm costs only the roles that used it.
 */
public enum WalletRole {

    /** Sends contract-creating transactions (token, suite and factory deployments). */
    DEPLOYER(null),
    /** Owns the token contracts: ownership, compliance and identity-registry wiring. */
    TOKEN_ADMIN(null),
    /** Mints, burns, freezes, pauses and forces transfers. */
    TOKEN_AGENT(null),
    /** Signs ONCHAINID claims and manages identities (EVM only). */
    CLAIM_ISSUER(ChainType.EVM),
    /** Operates the org, permission, trusted-issuer and dApp registries (EVM only). */
    ECOSYSTEM_OPERATOR(ChainType.EVM),
    /** Signs gas-sponsorship vouchers for the paymaster (EVM only). */
    PAYMASTER_VOUCHER(ChainType.EVM),
    /** Pays gas for transactions it holds no authority over (a bundler or executor account). */
    GAS_PAYER(null);

    private final ChainType onlyOn;

    WalletRole(ChainType onlyOn) {
        this.onlyOn = onlyOn;
    }

    /**
     * The roles the deployed contracts bind to one registry address: the factory only lets the registry wallet
     * deploy, and the token contracts it deploys are owned and administered by it.
     */
    public static final java.util.Set<WalletRole> REGISTRY_BOUND =
            java.util.Collections.unmodifiableSet(java.util.EnumSet.of(DEPLOYER, TOKEN_ADMIN, TOKEN_AGENT));

    /** Whether this role exists on chains of {@code type}. */
    public boolean appliesTo(ChainType type) {
        return onlyOn == null || onlyOn == type;
    }

    /**
     * The roles a wallet set as <em>the</em> default of a chain takes over: every role that exists on the chain
     * except the voucher signer, whose key is kept apart from the operator's deployment key on purpose.
     */
    public static List<WalletRole> authorityRolesOn(ChainType type) {
        return Arrays.stream(values())
                .filter(role -> role != PAYMASTER_VOUCHER && role.appliesTo(type))
                .toList();
    }
}
