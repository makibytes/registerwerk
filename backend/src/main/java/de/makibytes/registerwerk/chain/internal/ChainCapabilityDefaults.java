package de.makibytes.registerwerk.chain.internal;

import de.makibytes.registerwerk.chain.api.ChainConfig.ChainType;
import de.makibytes.registerwerk.chain.api.ChainCryptoCapability.Status;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;

import java.util.List;

/**
 * What a chain of each type is known to support, as the starting content of the capability registry. The notes are
 * deliberately plain: a scheme is PLANNED or POSSIBLE only to say what a chain would have to ship, not to promise a
 * date. The operator edits the status and the note afterwards; only ACTIVE needs a backend adapter, and only the pairs
 * listed here as ACTIVE have one.
 */
final class ChainCapabilityDefaults {

    record Default(String accountModel, AlgorithmId scheme, Status status, String note) {
        boolean implemented() {
            return status == Status.ACTIVE;
        }
    }

    private ChainCapabilityDefaults() {
    }

    static List<Default> forType(ChainType type) {
        return switch (type) {
            case EVM -> List.of(
                    new Default("EOA", AlgorithmId.ECDSA_SECP256K1, Status.ACTIVE,
                            "Operator wallets are externally owned accounts: one secp256k1 key is the account."),
                    new Default("SMART_ACCOUNT_4337", AlgorithmId.SLH_DSA_SHA2_128S, Status.ACTIVE,
                            "A registry account that needs an ECDSA and an SLH-DSA signature together, checked by an "
                                    + "ERC-7913 verifier contract."),
                    new Default("SMART_ACCOUNT_4337", AlgorithmId.ECDSA_SECP256K1, Status.PLANNED,
                            "A registry account always has a second, post-quantum signer: see the SLH-DSA entry."),
                    new Default("SMART_ACCOUNT_4337", AlgorithmId.ML_DSA_65, Status.PLANNED,
                            "A post-quantum signer through an ERC-7913 verifier contract; needs the verifier deployed."),
                    new Default("SMART_ACCOUNT_4337", AlgorithmId.FALCON_512, Status.POSSIBLE,
                            "Depends on the chain offering a verification precompile."));
            case SOLANA -> List.of(
                    new Default("SOLANA_ACCOUNT", AlgorithmId.ED25519, Status.ACTIVE,
                            "The account address is the Ed25519 public key."),
                    new Default("SOLANA_ACCOUNT", AlgorithmId.FALCON_512, Status.POSSIBLE,
                            "Post-quantum account or recovery keys, once the chain supports them."));
            case STARKNET -> List.of(
                    new Default("STARKNET_ACCOUNT", AlgorithmId.STARK_ECDSA, Status.ACTIVE,
                            "An account contract whose class verifies STARK-curve ECDSA; the class hash is set here."),
                    new Default("STARKNET_ACCOUNT", AlgorithmId.FALCON_512, Status.POSSIBLE,
                            "Needs an account class that verifies it; record its class hash here once declared."));
            case STELLAR -> List.of(
                    new Default("STELLAR_ACCOUNT", AlgorithmId.ED25519, Status.ACTIVE,
                            "The account address is the Ed25519 public key."),
                    new Default("STELLAR_ACCOUNT", AlgorithmId.ML_DSA_65, Status.POSSIBLE,
                            "Needs a signer type the chain does not have yet."));
            case CANTON -> List.of(
                    new Default("CANTON_PARTY", AlgorithmId.ED25519, Status.ACTIVE,
                            "The participant node holds a party's keys; Registerwerk does not sign for it."));
        };
    }

    static boolean implemented(ChainType type, String accountModel, AlgorithmId scheme) {
        return forType(type).stream().anyMatch(d ->
                d.implemented() && d.accountModel().equals(accountModel) && d.scheme() == scheme);
    }
}
