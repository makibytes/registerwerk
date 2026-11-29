package de.makibytes.registerwerk.blockchain.internal.deploy;

import org.p2p.solanaj.core.AccountMeta;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.TransactionInstruction;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Instruction encoding for the Token-2022 program (and the instructions it shares with classic SPL Token,
 * which take a {@code programId}). {@code Token2022GoldenTest} holds every encoding to the bytes the official
 * {@code @solana-program/token-2022} client produces.
 *
 * <p>An {@code OptionalNonZeroPubkey} field is 32 bytes with all zeros for "none"; a {@code COption<Pubkey>}
 * instruction argument is a one-byte tag followed by the key when present.
 */
public final class Token2022 {

    public static final PublicKey PROGRAM_ID = new PublicKey("TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb");
    public static final PublicKey CLASSIC_PROGRAM_ID = new PublicKey("TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA");

    public static final PublicKey ASSOCIATED_TOKEN_PROGRAM_ID =
            new PublicKey("ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL");
    private static final PublicKey SYSTEM_PROGRAM_ID = new PublicKey("11111111111111111111111111111111");

    private static final byte TRANSFER_CHECKED = 12;
    private static final byte MINT_TO_CHECKED = 14;
    private static final byte FREEZE_ACCOUNT = 10;
    private static final byte THAW_ACCOUNT = 11;
    private static final byte BURN_CHECKED = 15;
    private static final byte INITIALIZE_MINT_2 = 20;
    private static final byte INITIALIZE_MINT_CLOSE_AUTHORITY = 25;
    private static final byte CONFIDENTIAL_TRANSFER_EXTENSION = 27;
    private static final byte DEFAULT_ACCOUNT_STATE_EXTENSION = 28;
    private static final byte INTEREST_BEARING_MINT_EXTENSION = 33;
    private static final byte INITIALIZE_PERMANENT_DELEGATE = 35;
    private static final byte METADATA_POINTER_EXTENSION = 39;
    private static final byte PAUSABLE_EXTENSION = 44;

    private static final byte ACCOUNT_STATE_FROZEN = 2;
    /** First 8 bytes of sha256("spl_token_metadata_interface:initialize_account"). */
    private static final byte[] INITIALIZE_TOKEN_METADATA = {
            (byte) 0xd2, (byte) 0xe1, 0x1e, (byte) 0xa2, 0x58, (byte) 0xb8, 0x4d, (byte) 0x8d};

    private static final BigInteger U64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);

    private Token2022() {
    }

    // ── Mint initialisation (extensions first, then InitializeMint2, then metadata) ──────────────

    public static TransactionInstruction initializeMint2(
            PublicKey programId, PublicKey mint, int decimals, PublicKey mintAuthority, PublicKey freezeAuthority) {
        return onMint(programId, mint, bytes(new byte[]{INITIALIZE_MINT_2, (byte) decimals},
                mintAuthority.toByteArray(), new byte[]{1}, freezeAuthority.toByteArray()));
    }

    public static TransactionInstruction initializeMintCloseAuthority(PublicKey mint, PublicKey closeAuthority) {
        return onMint(PROGRAM_ID, mint,
                bytes(new byte[]{INITIALIZE_MINT_CLOSE_AUTHORITY, 1}, closeAuthority.toByteArray()));
    }

    public static TransactionInstruction initializePermanentDelegate(PublicKey mint, PublicKey delegate) {
        return onMint(PROGRAM_ID, mint, bytes(new byte[]{INITIALIZE_PERMANENT_DELEGATE}, delegate.toByteArray()));
    }

    /** Every new token account starts frozen: thawing it is how a holder is admitted. */
    public static TransactionInstruction initializeDefaultAccountStateFrozen(PublicKey mint) {
        return onMint(PROGRAM_ID, mint, new byte[]{DEFAULT_ACCOUNT_STATE_EXTENSION, 0, ACCOUNT_STATE_FROZEN});
    }

    public static TransactionInstruction initializePausableConfig(PublicKey mint, PublicKey authority) {
        return onMint(PROGRAM_ID, mint, bytes(new byte[]{PAUSABLE_EXTENSION, 0}, authority.toByteArray()));
    }

    public static TransactionInstruction initializeInterestBearingMint(
            PublicKey mint, PublicKey rateAuthority, short rateBasisPoints) {
        return onMint(PROGRAM_ID, mint, bytes(new byte[]{INTEREST_BEARING_MINT_EXTENSION, 0},
                rateAuthority.toByteArray(),
                ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(rateBasisPoints).array()));
    }

    public static TransactionInstruction initializeMetadataPointer(
            PublicKey mint, PublicKey authority, PublicKey metadataAddress) {
        return onMint(PROGRAM_ID, mint, bytes(new byte[]{METADATA_POINTER_EXTENSION, 0},
                authority.toByteArray(), metadataAddress.toByteArray()));
    }

    /**
     * @param auditorElgamalPubkey the 32-byte ElGamal key that can decrypt every confidential transfer amount
     */
    public static TransactionInstruction initializeConfidentialTransferMint(
            PublicKey mint, PublicKey authority, boolean autoApproveNewAccounts, byte[] auditorElgamalPubkey) {
        if (auditorElgamalPubkey.length != 32) {
            throw new IllegalArgumentException(
                    "An ElGamal public key is 32 bytes, got " + auditorElgamalPubkey.length);
        }
        return onMint(PROGRAM_ID, mint, bytes(new byte[]{CONFIDENTIAL_TRANSFER_EXTENSION, 0},
                authority.toByteArray(), new byte[]{(byte) (autoApproveNewAccounts ? 1 : 0)}, auditorElgamalPubkey));
    }

    /** Token metadata kept in the mint account itself (the metadata pointer names the mint). */
    public static TransactionInstruction initializeTokenMetadata(
            PublicKey mint, PublicKey updateAuthority, PublicKey mintAuthority,
            String name, String symbol, String uri) {
        return new TransactionInstruction(PROGRAM_ID, List.of(
                new AccountMeta(mint, false, true),
                new AccountMeta(updateAuthority, false, false),
                new AccountMeta(mint, false, false),
                new AccountMeta(mintAuthority, true, false)),
                bytes(INITIALIZE_TOKEN_METADATA, borshString(name), borshString(symbol), borshString(uri)));
    }

    /**
     * Bytes the program appends to the mint for this metadata: the TLV header, update authority, mint, the
     * three strings and an empty list of extra fields. The account must hold the rent for them up front.
     */
    public static int tokenMetadataLength(String name, String symbol, String uri) {
        return 4 + 32 + 32 + borshString(name).length + borshString(symbol).length + borshString(uri).length + 4;
    }

    // ── Registry operations ───────────────────────────────────────────────────────────────────

    public static TransactionInstruction freezeAccount(
            PublicKey programId, PublicKey tokenAccount, PublicKey mint, PublicKey freezeAuthority) {
        return stateChange(programId, FREEZE_ACCOUNT, tokenAccount, mint, freezeAuthority);
    }

    public static TransactionInstruction thawAccount(
            PublicKey programId, PublicKey tokenAccount, PublicKey mint, PublicKey freezeAuthority) {
        return stateChange(programId, THAW_ACCOUNT, tokenAccount, mint, freezeAuthority);
    }

    /** Pauses every transfer, mint and burn of the token. */
    public static TransactionInstruction pause(PublicKey mint, PublicKey authority) {
        return pausable((byte) 1, mint, authority);
    }

    public static TransactionInstruction resume(PublicKey mint, PublicKey authority) {
        return pausable((byte) 2, mint, authority);
    }

    /** {@code authority} is the account owner, a delegate, or the mint's permanent delegate. */
    public static TransactionInstruction transferChecked(
            PublicKey programId, PublicKey source, PublicKey mint, PublicKey destination, PublicKey authority,
            BigInteger amount, int decimals) {
        return new TransactionInstruction(programId, List.of(
                new AccountMeta(source, false, true),
                new AccountMeta(mint, false, false),
                new AccountMeta(destination, false, true),
                new AccountMeta(authority, true, false)),
                amountData(TRANSFER_CHECKED, amount, decimals));
    }

    public static TransactionInstruction burnChecked(
            PublicKey programId, PublicKey tokenAccount, PublicKey mint, PublicKey authority,
            BigInteger amount, int decimals) {
        return new TransactionInstruction(programId, List.of(
                new AccountMeta(tokenAccount, false, true),
                new AccountMeta(mint, false, true),
                new AccountMeta(authority, true, false)),
                amountData(BURN_CHECKED, amount, decimals));
    }

    public static TransactionInstruction mintToChecked(
            PublicKey programId, PublicKey mint, PublicKey destination, PublicKey authority,
            BigInteger amount, int decimals) {
        return new TransactionInstruction(programId, List.of(
                new AccountMeta(mint, false, true),
                new AccountMeta(destination, false, true),
                new AccountMeta(authority, true, false)),
                amountData(MINT_TO_CHECKED, amount, decimals));
    }

    // ── Associated token accounts ─────────────────────────────────────────

    /** The one canonical token account of {@code owner} for {@code mint}. */
    public static PublicKey associatedTokenAddress(PublicKey owner, PublicKey mint, PublicKey tokenProgram) {
        try {
            return PublicKey.findProgramAddress(List.of(owner.toByteArray(), tokenProgram.toByteArray(),
                    mint.toByteArray()), ASSOCIATED_TOKEN_PROGRAM_ID).getAddress();
        } catch (Exception e) {
            throw new IllegalStateException("Could not derive the token account of " + owner.toBase58(), e);
        }
    }

    /** Creates {@link #associatedTokenAddress} unless it exists; the payer funds the rent. */
    public static TransactionInstruction createAssociatedTokenIdempotent(
            PublicKey payer, PublicKey owner, PublicKey mint, PublicKey tokenProgram) {
        return new TransactionInstruction(ASSOCIATED_TOKEN_PROGRAM_ID, List.of(
                new AccountMeta(payer, true, true),
                new AccountMeta(associatedTokenAddress(owner, mint, tokenProgram), false, true),
                new AccountMeta(owner, false, false),
                new AccountMeta(mint, false, false),
                new AccountMeta(SYSTEM_PROGRAM_ID, false, false),
                new AccountMeta(tokenProgram, false, false)), new byte[]{1});
    }

    // ── Encoding helpers ──────────────────────────────────────────────────────────────────────

    private static TransactionInstruction onMint(PublicKey programId, PublicKey mint, byte[] data) {
        return new TransactionInstruction(programId, List.of(new AccountMeta(mint, false, true)), data);
    }

    private static TransactionInstruction stateChange(
            PublicKey programId, byte instruction, PublicKey tokenAccount, PublicKey mint, PublicKey authority) {
        return new TransactionInstruction(programId, List.of(
                new AccountMeta(tokenAccount, false, true),
                new AccountMeta(mint, false, false),
                new AccountMeta(authority, true, false)),
                new byte[]{instruction});
    }

    private static TransactionInstruction pausable(byte instruction, PublicKey mint, PublicKey authority) {
        return new TransactionInstruction(PROGRAM_ID, List.of(
                new AccountMeta(mint, false, true),
                new AccountMeta(authority, true, false)),
                new byte[]{PAUSABLE_EXTENSION, instruction});
    }

    private static byte[] amountData(byte instruction, BigInteger amount, int decimals) {
        if (amount.signum() <= 0 || amount.compareTo(U64_MAX) > 0) {
            throw new IllegalArgumentException("Token amount must be between 1 and 2^64-1, got " + amount);
        }
        return ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
                .put(instruction).putLong(amount.longValue()).put((byte) decimals).array();
    }

    private static byte[] borshString(String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(4 + utf8.length).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(utf8.length).put(utf8).array();
    }

    private static byte[] bytes(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
