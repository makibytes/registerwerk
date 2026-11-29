package de.makibytes.registerwerk.blockchain.internal.deploy;

import org.p2p.solanaj.core.AccountMeta;
import org.p2p.solanaj.core.PublicKey;
import org.p2p.solanaj.core.TransactionInstruction;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * Instructions only the tests need: the registry does not (yet) create token accounts or mint on Solana, so
 * the validator tests set up holders with these. Checked against the golden vectors like the production ones.
 */
public final class Token2022TestInstructions {

    public static final PublicKey ASSOCIATED_TOKEN_PROGRAM_ID =
            new PublicKey("ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL");
    private static final PublicKey SYSTEM_PROGRAM_ID = new PublicKey("11111111111111111111111111111111");

    private Token2022TestInstructions() {
    }

    public static PublicKey associatedTokenAccount(PublicKey owner, PublicKey mint) {
        return associatedTokenAccount(owner, mint, Token2022.PROGRAM_ID);
    }

    public static PublicKey associatedTokenAccount(PublicKey owner, PublicKey mint, PublicKey tokenProgram) {
        try {
            return PublicKey.findProgramAddress(List.of(owner.toByteArray(), tokenProgram.toByteArray(),
                    mint.toByteArray()), ASSOCIATED_TOKEN_PROGRAM_ID).getAddress();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static TransactionInstruction createAssociatedTokenIdempotent(PublicKey payer, PublicKey owner,
                                                                         PublicKey mint) {
        return createAssociatedTokenIdempotent(payer, owner, mint, Token2022.PROGRAM_ID);
    }

    public static TransactionInstruction createAssociatedTokenIdempotent(PublicKey payer, PublicKey owner,
                                                                         PublicKey mint, PublicKey tokenProgram) {
        return new TransactionInstruction(ASSOCIATED_TOKEN_PROGRAM_ID, List.of(
                new AccountMeta(payer, true, true),
                new AccountMeta(associatedTokenAccount(owner, mint, tokenProgram), false, true),
                new AccountMeta(owner, false, false),
                new AccountMeta(mint, false, false),
                new AccountMeta(SYSTEM_PROGRAM_ID, false, false),
                new AccountMeta(tokenProgram, false, false)), new byte[]{1});
    }

    public static TransactionInstruction mintToChecked(PublicKey mint, PublicKey destination, PublicKey authority,
                                                       BigInteger amount) {
        ByteBuffer data = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN);
        data.put((byte) 14).putLong(amount.longValue()).put((byte) 0);
        return new TransactionInstruction(Token2022.PROGRAM_ID, List.of(
                new AccountMeta(mint, false, true),
                new AccountMeta(destination, false, true),
                new AccountMeta(authority, true, false)), data.array());
    }
}
