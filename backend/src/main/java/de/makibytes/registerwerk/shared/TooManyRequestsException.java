package de.makibytes.registerwerk.shared;

/** A rate limit was hit: answered with 429 and {@code Retry-After}. */
public class TooManyRequestsException extends RuntimeException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(String message, long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    /** Whole seconds, at least 1, after which the same request may be made again. */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
