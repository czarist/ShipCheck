package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.Cancellation;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

@Tag("unit")
class TextAndIdsTest {

    // ---- Text ----------------------------------------------------------------------------------

    @Test
    void givenStringsWithSupplementaryCharacters_whenCompared_thenTheOrderIsByCodePoint() {
        assertTrue(Text.compareCodePoints("a", "b") < 0);
        assertTrue(Text.compareCodePoints("b", "a") > 0);
        assertEquals(0, Text.compareCodePoints("same", "same"));
        assertTrue(Text.compareCodePoints("ab", "abc") < 0, "a prefix sorts first");
        assertTrue(Text.compareCodePoints("abc", "ab") > 0);
        assertTrue(Text.compareCodePoints("", "a") < 0);
        assertTrue(Text.compareCodePoints("Z", "a") < 0, "ordinal, not locale: capitals first");
        assertTrue(Text.compareCodePoints("Ａ", "😀") < 0);
        assertTrue(Text.compareCodePoints("😀", "😁") < 0);
    }

    @Test
    void givenText_whenMeasured_thenTheLengthCountsCodePoints() {
        assertEquals(0, Text.length(""));
        assertEquals(3, Text.length("abc"));
        assertEquals(2, Text.length("😀😀"));
    }

    @Test
    void givenControlCharacters_whenReplaced_thenOnlyCcBecomesTheReplacementCharacter() {
        assertEquals("a�b", Text.replaceControls("a\u0001b"));
        assertEquals("��", Text.replaceControls("\t\n"));
        assertEquals("�", Text.replaceControls("\u0085"));
        assertEquals("a‮b‏c­d", Text.replaceControls("a‮b‏c­d"), "bidi and format controls stay");
        assertEquals("😀�😀", Text.replaceControls("😀\u0000😀"));
        String clean = "nothing to replace";
        assertSame(clean, Text.replaceControls(clean));
        assertTrue(Text.hasControls("a\u0000"));
        assertFalse(Text.hasControls("a‮"));
    }

    // ---- Ids -----------------------------------------------------------------------------------

    @Test
    void givenNewIds_whenGenerated_thenTheyAreVersionSevenVariantTwoAndIncreasing() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            ids.add(Ids.next());
        }

        for (UUID id : ids) {
            assertEquals(7, id.version());
            assertEquals(2, id.variant());
            assertEquals(id.toString().toLowerCase(), id.toString());
        }
        for (int i = 1; i < ids.size(); i++) {
            assertTrue(ids.get(i - 1).toString().compareTo(ids.get(i).toString()) < 0, "strictly increasing as text");
        }
        assertEquals(5000, new HashSet<>(ids).size());
    }

    @Test
    void givenAClockThatStandsStillOrGoesBack_whenIdsAreGenerated_thenTheyStillIncrease() {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        Ids ids = new Ids(clock::get, new SecureRandom());
        List<UUID> made = new ArrayList<>();

        for (int i = 0; i < 6000; i++) {
            made.add(ids.generate());
        }
        clock.set(1_699_999_999_000L);
        made.add(ids.generate());
        clock.set(1_700_000_005_000L);
        made.add(ids.generate());

        for (int i = 1; i < made.size(); i++) {
            assertTrue(made.get(i - 1).toString().compareTo(made.get(i).toString()) < 0, "at " + i);
        }
        // the first ids carry the time of the clock
        long millis = made.get(0).getMostSignificantBits() >>> 16;
        assertEquals(1_700_000_000_000L, millis);
    }

    @Test
    void givenATextThatIsNotTheCanonicalForm_whenParsed_thenNoIdIsNamed() {
        String canonical = "0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11";

        assertEquals(Optional.of(UUID.fromString(canonical)), Ids.parse(canonical));
        for (String text : new String[] {
            canonical.toUpperCase(),
            "{" + canonical + "}",
            canonical.replace("-", ""),
            "urn:uuid:" + canonical,
            " " + canonical,
            canonical + "\n",
            canonical + "0",
            "0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c1",
            "%30198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c11",
            "0198f3c2-7b1e-7c3a-9d41-5a6f0e2b8c1g",
            "",
            "null"
        }) {
            assertEquals(Optional.empty(), Ids.parse(text), text);
        }
        assertEquals(Optional.empty(), Ids.parse(null));
        assertNotEquals(Optional.empty(), Ids.parse(Ids.next().toString()));
    }

    // ---- Cancellation --------------------------------------------------------------------------

    @Test
    void givenACancellation_whenAskedToThrow_thenItThrowsOnlyWhenCancelledOrInterrupted() throws Exception {
        Cancellation never = () -> false;
        Cancellation always = () -> true;

        never.throwIfCancelled();
        assertThrows(InterruptedException.class, always::throwIfCancelled);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, never::throwIfCancelled);
        } finally {
            Thread.interrupted();
        }
    }
}
