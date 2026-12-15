package io.shipcheck.backend.core;

import java.security.SecureRandom;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Resource ids (docs/api.md, "Ids and timestamps"): UUID version 7 (RFC 9562), assigned here, ordered by
 * creation time, and only the canonical lowercase hyphenated form names a resource.
 */
public final class Ids {

    private static final Pattern CANONICAL =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private static final Ids DEFAULT = new Ids(System::currentTimeMillis, new SecureRandom());

    private final LongSupplier clock;
    private final SecureRandom random;
    private long lastMillis = -1;
    private int counter;

    Ids(LongSupplier clock, SecureRandom random) {
        this.clock = clock;
        this.random = random;
    }

    /** A new id. Ids made by this process are strictly increasing, also within one millisecond. */
    public static UUID next() {
        return DEFAULT.generate();
    }

    synchronized UUID generate() {
        long millis = Math.max(clock.getAsLong(), lastMillis);
        if (millis == lastMillis) {
            // The 12 bits of rand_a count ids of the same millisecond; when they run out, borrow the next one.
            if (++counter > 0xFFF) {
                millis++;
                counter = 0;
            }
        } else {
            counter = random.nextInt(0x400);
        }
        lastMillis = millis;
        long high = (millis << 16) | 0x7000L | counter;
        long low = (random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(high, low);
    }

    /** The id named by a path segment, or empty when it is not the canonical form (the resource then does not exist). */
    public static Optional<UUID> parse(String text) {
        if (text == null || !CANONICAL.matcher(text).matches()) {
            return Optional.empty();
        }
        return Optional.of(UUID.fromString(text));
    }
}
