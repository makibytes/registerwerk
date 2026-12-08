package de.makibytes.registerwerk.crypto.internal;

/** A loopback RFC 3161 timestamp authority for tests outside this package (the fixtures here stay package-private). */
public final class TestTimestampAuthority implements AutoCloseable {

    private final TestTsa tsa;

    private TestTimestampAuthority(TestTsa tsa) {
        this.tsa = tsa;
    }

    public static TestTimestampAuthority start() {
        try {
            return new TestTimestampAuthority(new TestTsa(new TestPki(null)));
        } catch (Exception e) {
            throw new IllegalStateException("The test timestamp authority did not start", e);
        }
    }

    /** The URL for {@code registerwerk.docsig.tsa-url}. */
    public String url() {
        return tsa.url();
    }

    public int requests() {
        return tsa.requests.get();
    }

    @Override
    public void close() {
        tsa.close();
    }
}
