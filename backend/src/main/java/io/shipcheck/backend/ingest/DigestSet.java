package io.shipcheck.backend.ingest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * A set of names that remembers each one as 128 bits of its SHA-256 digest, in two {@code long} arrays with open
 * addressing: a few dozen bytes a name whatever its length (17 bytes of table per slot, and the tables are at most
 * twice as large as the names), so remembering 200000 case-folded names (the entry limit) costs a few megabytes
 * and never a 1024-character string each. Two different names collide with a
 * probability of about 2^-90 for that many names, which would only skip a file as a duplicate.
 */
final class DigestSet {

    private long[] high = new long[1024];
    private long[] low = new long[1024];
    private boolean[] used = new boolean[1024];
    private int size;
    private final MessageDigest digest;

    DigestSet() {
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    /** True when the name was not in the set (and now is). */
    boolean add(String name) {
        byte[] hash = digest.digest(name.getBytes(StandardCharsets.UTF_8));
        long h = toLong(hash, 0);
        long l = toLong(hash, 8);
        if ((size + 1) * 2 > used.length) {
            grow();
        }
        if (!insert(h, l, high, low, used)) {
            return false;
        }
        size++;
        return true;
    }

    long size() {
        return size;
    }

    private static boolean insert(long h, long l, long[] highs, long[] lows, boolean[] taken) {
        int mask = taken.length - 1;
        int slot = (int) (h ^ (h >>> 32)) & mask;
        while (taken[slot]) {
            if (highs[slot] == h && lows[slot] == l) {
                return false;
            }
            slot = (slot + 1) & mask;
        }
        taken[slot] = true;
        highs[slot] = h;
        lows[slot] = l;
        return true;
    }

    private void grow() {
        long[] newHigh = new long[high.length * 2];
        long[] newLow = new long[high.length * 2];
        boolean[] newUsed = new boolean[high.length * 2];
        for (int i = 0; i < used.length; i++) {
            if (used[i]) {
                insert(high[i], low[i], newHigh, newLow, newUsed);
            }
        }
        high = newHigh;
        low = newLow;
        used = newUsed;
    }

    private static long toLong(byte[] bytes, int offset) {
        long value = 0;
        for (int i = 0; i < 8; i++) {
            value = (value << 8) | (bytes[offset + i] & 0xFF);
        }
        return value;
    }
}
