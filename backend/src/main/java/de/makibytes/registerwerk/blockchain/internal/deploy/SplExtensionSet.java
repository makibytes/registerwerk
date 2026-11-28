package de.makibytes.registerwerk.blockchain.internal.deploy;

import de.makibytes.registerwerk.deployment.api.TokenStandard;

import java.util.List;

/**
 * Preset combinations of Token-2022 extensions for Registerwerk securities. Every preset deploys with the
 * registry wallet as mint, freeze and extension authority, and with 0 decimals (the register counts whole
 * units).
 *
 * <pre>
 * NONE          — plain Token-2022 mint ({@code SPL_2022})
 * BOND          — Default Account State (frozen) + Pausable + Permanent Delegate + Mint Close Authority
 *                 + Interest-Bearing + Metadata Pointer and Token Metadata
 * CONFIDENTIAL  — Default Account State (frozen) + Pausable + Permanent Delegate + Confidential Transfers
 *                 + Metadata Pointer and Token Metadata
 * </pre>
 *
 * <p>Compliance model: every new token account starts <b>frozen</b>, so only accounts the registry thaws
 * (after screening the owner) can hold or move tokens; freezing blocks one account, pausing stops the whole
 * token. No custom on-chain program is involved. The permanent delegate lets the registry transfer or burn
 * without the holder (eWpG §24, §26).
 *
 * <p><b>Limit of {@code CONFIDENTIAL}:</b> the permanent delegate reaches only the <em>public</em> balance. A
 * holder's confidential balance can be moved or burned only with proofs made from the holder's own ElGamal
 * secret key, so the registry cannot force-transfer or cancel it; it can only freeze the account.
 */
public enum SplExtensionSet {
    NONE(List.of()),
    BOND(List.of(Extension.MINT_CLOSE_AUTHORITY, Extension.PERMANENT_DELEGATE, Extension.DEFAULT_ACCOUNT_STATE,
            Extension.PAUSABLE, Extension.INTEREST_BEARING, Extension.METADATA_POINTER)),
    CONFIDENTIAL(List.of(Extension.PERMANENT_DELEGATE, Extension.DEFAULT_ACCOUNT_STATE, Extension.PAUSABLE,
            Extension.METADATA_POINTER, Extension.CONFIDENTIAL_TRANSFER_MINT));

    /** A fixed-size mint extension and the length of its data. Token metadata is variable and sized apart. */
    enum Extension {
        MINT_CLOSE_AUTHORITY(32),
        PERMANENT_DELEGATE(32),
        DEFAULT_ACCOUNT_STATE(1),
        PAUSABLE(33),
        INTEREST_BEARING(52),
        METADATA_POINTER(64),
        CONFIDENTIAL_TRANSFER_MINT(65);

        private final int dataLength;

        Extension(int dataLength) {
            this.dataLength = dataLength;
        }
    }

    private static final int BASE_MINT_LENGTH = 82;
    /** With extensions, a mint is padded to the token-account length, followed by a one-byte account type. */
    private static final int EXTENDED_BASE_LENGTH = 165 + 1;
    private static final int TLV_HEADER_LENGTH = 4;

    private final List<Extension> extensions;

    SplExtensionSet(List<Extension> extensions) {
        this.extensions = extensions;
    }

    /** The preset a Solana token standard is deployed with. */
    public static SplExtensionSet forStandard(TokenStandard standard) {
        return switch (standard) {
            case SPL, SPL_2022 -> NONE;
            case SPL_2022_BOND -> BOND;
            case SPL_2022_CONFIDENTIAL -> CONFIDENTIAL;
            default -> throw new IllegalArgumentException(standard + " is not a Solana token standard");
        };
    }

    /** Whether the mint carries the registry controls: frozen-by-default, pause and permanent delegate. */
    public boolean hasRegistryControls() {
        return this != NONE;
    }

    /** Mint account length at creation, without the token metadata the program appends later. */
    int mintAccountSize() {
        if (extensions.isEmpty()) {
            return BASE_MINT_LENGTH;
        }
        return EXTENDED_BASE_LENGTH + extensions.stream().mapToInt(e -> TLV_HEADER_LENGTH + e.dataLength).sum();
    }
}
