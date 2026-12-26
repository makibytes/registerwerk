package de.makibytes.registerwerk.trading.internal;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** What the DvP contract says about a trade. */
interface DvpChain {

    /** The contract's {@code TradeState}, in its order. */
    enum State { NONE, LOCKED, SETTLED, CANCELLED }

    /**
     * @param termsHash of the trade on chain; all zeroes while there is none
     * @param blockTime of the block the answer was read at
     */
    record Trade(State state, String termsHash, Instant blockTime) {
    }

    /** The newest block's time on that chain, which is the clock the contract enforces deadlines by. */
    Optional<Instant> blockTime(UUID chainConfigId);

    /** At the newest block: good for what to offer a user, never for moving the register. */
    Optional<Trade> latest(TradeDvp terms);

    /** At the newest final block, agreed by every healthy node. Empty while there is no answer to act on. */
    Optional<Trade> confirmed(TradeDvp terms);
}
