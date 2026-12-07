package de.makibytes.registerwerk.crypto.internal;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.List;

/** A {@code CK_ATTRIBUTE} array, laid out in native memory only for the call that needs it. */
final class Pkcs11Template {

    private record Entry(long type, byte[] value) { }

    private final List<Entry> entries = new ArrayList<>();

    Pkcs11Template ulong(long type, long value) {
        byte[] bytes = new byte[8];
        MemorySegment.ofArray(bytes).set(ValueLayout.JAVA_LONG_UNALIGNED, 0, value);
        entries.add(new Entry(type, bytes));
        return this;
    }

    Pkcs11Template bool(long type, boolean value) {
        entries.add(new Entry(type, new byte[]{(byte) (value ? 1 : 0)}));
        return this;
    }

    Pkcs11Template bytes(long type, byte[] value) {
        entries.add(new Entry(type, value.clone()));
        return this;
    }

    int size() {
        return entries.size();
    }

    MemorySegment build(Arena arena) {
        MemorySegment array = arena.allocate(Cryptoki.ATTRIBUTE_SIZE * Math.max(1, entries.size()), 8);
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            MemorySegment value = arena.allocate(Math.max(1, entry.value().length), 8);
            MemorySegment.copy(entry.value(), 0, value, ValueLayout.JAVA_BYTE, 0, entry.value().length);
            long offset = Cryptoki.ATTRIBUTE_SIZE * i;
            array.set(ValueLayout.JAVA_LONG, offset, entry.type());
            array.set(ValueLayout.ADDRESS, offset + 8, value);
            array.set(ValueLayout.JAVA_LONG, offset + 16, (long) entry.value().length);
        }
        return array;
    }
}
