package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.wallet.api.OperatorWallet.WalletType;

/**
 * How an operator wallet is an account on its chain. An EOA is its key; every other model is an account with its own
 * address and rules whose signers are keys, and which can therefore change its signer set, or its signature scheme,
 * without changing its address.
 */
public enum AccountModel {
    /** An externally owned account: the address is derived from the one key. */
    EOA(WalletType.EVM),
    /** An ERC-4337 smart account whose validator decides which signatures it accepts. */
    SMART_ACCOUNT_4337(WalletType.EVM),
    STARKNET_ACCOUNT(WalletType.STARKNET),
    SOLANA_ACCOUNT(WalletType.SOLANA),
    STELLAR_ACCOUNT(WalletType.STELLAR),
    /** A party of a Canton participant, which holds its keys. */
    CANTON_PARTY(WalletType.CANTON);

    private final WalletType walletType;

    AccountModel(WalletType walletType) {
        this.walletType = walletType;
    }

    /** The wallet type that can be an account of this model. */
    public WalletType walletType() {
        return walletType;
    }

    /** The model of a wallet that is created with one key of its own: what each chain type has today. */
    public static AccountModel nativeFor(WalletType type) {
        return switch (type) {
            case EVM -> EOA;
            case SOLANA -> SOLANA_ACCOUNT;
            case STARKNET -> STARKNET_ACCOUNT;
            case STELLAR -> STELLAR_ACCOUNT;
            case CANTON -> CANTON_PARTY;
        };
    }
}
