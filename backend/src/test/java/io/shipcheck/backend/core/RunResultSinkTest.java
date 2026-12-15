package io.shipcheck.backend.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.module.InvalidResultException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** The door of a module's result document (docs/module-interface.md, "The result document"). */
@Tag("unit")
class RunResultSinkTest {

    private static final String SCHEMA = "sample.summary/1";

    private static RunResultSink sink() {
        return new RunResultSink("sample");
    }

    private static Map<String, Object> map(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static Map<String, Object> nested(int levels) {
        Map<String, Object> inner = map();
        for (int i = 1; i < levels; i++) {
            inner = map("m", inner);
        }
        return inner;
    }

    @Test
    void givenAValidDocument_whenPut_thenItIsKeptAsCanonicalJsonWithSortedNames() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("b", 1, "a", List.of("x", 2L, true), "c", null, "d", map("z", false, "y", "text")));

        RunResultSink.Stored stored = sink.result().orElseThrow();
        assertEquals(SCHEMA, stored.schema());
        assertEquals("{\"a\":[\"x\",2,true],\"b\":1,\"c\":null,\"d\":{\"y\":\"text\",\"z\":false}}", stored.json());
    }

    @Test
    void givenNothingPut_whenAsked_thenThereIsNoResult() {
        assertTrue(sink().result().isEmpty());
    }

    @Test
    void givenTwoPutsWithTheSameSchema_whenRead_thenTheSecondReplacesTheFirst() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("a", 1));
        sink.put(SCHEMA, map("a", 2));

        assertEquals("{\"a\":2}", sink.result().orElseThrow().json());
    }

    @Test
    void givenAnotherSchemaAfterTheFirst_whenPut_thenItIsRefusedAndTheFirstStays() {
        RunResultSink sink = sink();
        sink.put(SCHEMA, map("a", 1));

        assertThrows(InvalidResultException.class, () -> sink.put("sample.other/1", map("a", 2)));

        assertEquals("{\"a\":1}", sink.result().orElseThrow().json());
    }

    @Test
    void givenASchemaOutsideTheNamespaceOrTheShape_whenPut_thenItIsRefused() {
        RunResultSink sink = sink();

        for (String schema : new String[] {
            null, "", "sample.summary", "sample.summary/0", "sample.summary/01", "sample.Summary/1", "other.summary/1",
            "sample.summary/1 ", "samplexsummary/1", "sample./1", "sample.1a/1", "sample.summary/1".repeat(10)
        }) {
            assertThrows(InvalidResultException.class, () -> sink.put(schema, map()), String.valueOf(schema));
        }
        assertTrue(sink.result().isEmpty());
    }

    @Test
    void givenAModuleIdWithRegexCharacters_whenPutUnderThatNamespace_thenItIsLiteral() {
        RunResultSink sink = new RunResultSink("a.b");

        assertThrows(InvalidResultException.class, () -> sink.put("axb.summary/1", map()));
        sink.put("a.b.summary/1", map());
        assertTrue(sink.result().isPresent());
    }

    @Test
    void givenANullDocument_whenPut_thenItIsRefused() {
        assertThrows(InvalidResultException.class, () -> sink().put(SCHEMA, null));
    }

    @Test
    void givenValuesThatAreNotJson_whenPut_thenTheyAreRefused() {
        RunResultSink sink = sink();

        for (Object bad : new Object[] {1.5, 1.5f, (short) 1, (byte) 1, new Object(), 'c', java.math.BigInteger.ONE, new int[0]}) {
            assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("a", bad)), String.valueOf(bad));
        }
        Map<Object, Object> nonStringKey = new HashMap<>();
        nonStringKey.put(1, "x");
        @SuppressWarnings({"unchecked", "rawtypes"})
        Map<String, Object> raw = (Map) nonStringKey;
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, raw));
    }

    @Test
    void givenAnIntegerAndALong_whenPut_thenBothAreIntegersInTheJson() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("a", Integer.valueOf(7), "b", Long.MAX_VALUE, "c", Long.MIN_VALUE));

        assertEquals("{\"a\":7,\"b\":9223372036854775807,\"c\":-9223372036854775808}", sink.result().orElseThrow().json());
    }

    @Test
    void givenControlCharactersAndALoneSurrogate_whenPut_thenTheyAreReplacedInNamesAndValues() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("a\nb", "x\u0000y\ud800z", "k", List.of("t\u007f")));

        assertEquals("{\"a�b\":\"x�y�z\",\"k\":[\"t�\"]}", sink.result().orElseThrow().json());
    }

    @Test
    void givenQuotesBackslashesAndNonAscii_whenPut_thenTheJsonIsEscapedAndNotAscii() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("a", "q\"b\\c/d é 😀"));

        assertEquals("{\"a\":\"q\\\"b\\\\c/d é 😀\"}", sink.result().orElseThrow().json());
    }

    @Test
    void givenTwoNamesThatAreTheSameOnceSanitized_whenPut_thenItIsRefused() {
        assertThrows(InvalidResultException.class, () -> sink().put(SCHEMA, map("a\nb", 1, "a\tb", 2)));
    }

    @Test
    void givenNamesAtTheEdge_whenPut_thenFortyCodePointsPassAndEmptyOrLongerFail() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("n".repeat(40), 1));
        sink.put(SCHEMA, map("😀".repeat(40), 1));
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("n".repeat(41), 1)));
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("", 1)));
    }

    @Test
    void givenStringsAtTheEdge_whenPut_thenOneThousandTwentyFourCodePointsPassAndMoreFail() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map("a", "s".repeat(1024)));
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("a", "s".repeat(1025))));
    }

    @Test
    void givenNestingAtTheEdge_whenPut_thenEightLevelsPassAndNineFail() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, nested(8));
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, nested(9)));
    }

    @Test
    void givenAListAsALevel_whenNestingIsCounted_thenTheListCountsToo() {
        RunResultSink sink = sink();

        // root (1) -> list (2) -> list (3) -> ... -> eight levels in all
        Object value = "leaf";
        for (int i = 0; i < 7; i++) {
            value = List.of(value);
        }
        sink.put(SCHEMA, map("a", value));
        Object tooDeep = List.of(value);
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("a", tooDeep)));
    }

    @Test
    void givenTenThousandValues_whenPut_thenTheyPassAndOneMoreFails() {
        RunResultSink sink = sink();
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            items.add(i % 2);
        }
        // the member "a" itself counts as one value, so 9999 items are the 10000th value
        sink.put(SCHEMA, map("a", new ArrayList<>(items.subList(0, 9_999))));
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("a", items)));
    }

    @Test
    void givenADocumentOfExactly64KiB_whenPut_thenItPassesAndOneByteMoreFails() {
        RunResultSink sink = sink();
        // {"a":[ + 65 strings of 1000 characters (1002 bytes each, 64 commas) + one of 331 + comma + ]} = 65536 bytes
        List<Object> items = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            items.add("s".repeat(1000));
        }
        items.add("s".repeat(331));
        sink.put(SCHEMA, map("a", items));
        assertEquals(65_536, sink.result().orElseThrow().json().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);

        List<Object> over = new ArrayList<>(items);
        over.set(65, "s".repeat(332));
        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("a", over)));
    }

    @Test
    void givenMultiByteText_whenTheDocumentIsMeasured_thenBytesCountNotCharacters() {
        RunResultSink sink = sink();
        List<Object> items = new ArrayList<>();
        // 1000 emoji are 4000 bytes each in UTF-8; 17 of them are 68000 bytes
        for (int i = 0; i < 17; i++) {
            items.add("😀".repeat(1000));
        }

        assertThrows(InvalidResultException.class, () -> sink.put(SCHEMA, map("a", items)));
    }

    @Test
    void givenAClosedSink_whenPut_thenTheLateCallIsIgnoredEvenWithAnInvalidDocumentSchemaCheckFirst() {
        RunResultSink sink = sink();
        sink.put(SCHEMA, map("a", 1));
        sink.close();

        sink.put(SCHEMA, map("a", 2));
        assertThrows(InvalidResultException.class, () -> sink.put("other.x/1", map()));

        assertEquals("{\"a\":1}", sink.result().orElseThrow().json());
    }

    @Test
    void givenAClosedSinkThatNeverGotADocument_whenPut_thenItStaysEmpty() {
        RunResultSink sink = sink();
        sink.close();

        sink.put(SCHEMA, map("a", 1));

        assertTrue(sink.result().isEmpty());
    }

    @Test
    void givenAnEmptyDocument_whenPut_thenItIsAnEmptyObject() {
        RunResultSink sink = sink();

        sink.put(SCHEMA, map());

        assertEquals("{}", sink.result().orElseThrow().json());
    }
}
