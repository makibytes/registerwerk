package de.makibytes.registerwerk.blockchain.api;

import java.util.UUID;

/**
 * A Canton instrument: the CIP-0056 instrument id, whose admin is the registry party and whose id is the
 * Registerwerk asset id. Its address ({@code <admin>#<id>}; party ids cannot contain {@code #}) is what a
 * Canton deployment records as its contract address. Unlike contract ids, which change with every
 * consuming choice, it never changes; the admin part also keeps other parties' instruments that reuse an
 * asset id apart from the registry's.
 */
public record CantonInstrument(String admin, String id) {

    private static final char SEPARATOR = '#';

    public CantonInstrument {
        if (admin == null || admin.isBlank() || admin.indexOf(SEPARATOR) >= 0 || id == null || id.isBlank()) {
            throw new IllegalArgumentException("A Canton instrument needs an admin party and an id");
        }
    }

    public static CantonInstrument of(String admin, UUID assetId) {
        return new CantonInstrument(admin, assetId.toString());
    }

    public static CantonInstrument parse(String address) {
        int separator = address == null ? -1 : address.indexOf(SEPARATOR);
        if (separator < 0) {
            throw new IllegalStateException("Not a Canton instrument address: " + address);
        }
        return new CantonInstrument(address.substring(0, separator), address.substring(separator + 1));
    }

    public String address() {
        return admin + SEPARATOR + id;
    }
}
