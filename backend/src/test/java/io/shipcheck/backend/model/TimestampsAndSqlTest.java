package io.shipcheck.backend.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** Timestamp format of docs/api.md and the LIKE escaping of the path prefix. */
@Tag("unit")
class TimestampsAndSqlTest {

    @Test
    void givenAnInstant_whenFormatted_thenItHasExactlyThreeDecimalsAndAZ() {
        assertEquals("2026-12-15T14:03:22.418Z", Timestamps.format(Instant.parse("2026-12-15T14:03:22.418Z")));
        assertEquals("2026-12-15T14:03:22.000Z", Timestamps.format(Instant.parse("2026-12-15T14:03:22Z")));
        assertEquals("2026-12-15T14:03:22.418Z", Timestamps.format(Instant.parse("2026-12-15T14:03:22.418999999Z")));
        assertEquals("2026-12-15T14:03:22.400Z", Timestamps.format(Instant.parse("2026-12-15T14:03:22.4Z")));
        assertNull(Timestamps.format((Instant) null));
        assertNull(Timestamps.format((OffsetDateTime) null));
    }

    @Test
    void givenATimeWithAnOffset_whenFormatted_thenItIsConvertedToUtc() {
        OffsetDateTime time = OffsetDateTime.of(2026, 12, 15, 11, 3, 22, 418_000_000, ZoneOffset.ofHours(-3));

        assertEquals("2026-12-15T14:03:22.418Z", Timestamps.format(time));
    }

    @Test
    void givenNow_whenTaken_thenItIsAtTheMillisecondPrecisionOfTheColumn() {
        Instant now = Timestamps.now();

        assertEquals(0, now.getNano() % 1_000_000);
        assertEquals(OffsetDateTime.ofInstant(now, ZoneOffset.UTC), Timestamps.toDatabase(now));
        assertEquals(0, Timestamps.toDatabase(Instant.parse("2026-12-15T14:03:22.418999999Z")).getNano() % 1_000_000);
        assertEquals(ZoneOffset.UTC, Timestamps.toDatabase(now).getOffset());
    }

    @Test
    void givenAPrefix_whenTurnedIntoALikePattern_thenWildcardsAndTheEscapeAreEscaped() {
        assertEquals("Data/%", Sql.likePrefix("Data/"));
        assertEquals("100\\%\\_done\\\\%", Sql.likePrefix("100%_done\\"));
        assertEquals("\\%\\%%", Sql.likePrefix("%%"));
        assertEquals("%", Sql.likePrefix(""));
        assertEquals("🎮/%", Sql.likePrefix("🎮/"));
    }
}
