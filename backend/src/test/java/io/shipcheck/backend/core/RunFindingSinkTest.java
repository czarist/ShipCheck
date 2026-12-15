package io.shipcheck.backend.core;

import static io.shipcheck.backend.support.Modules.descriptor;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.shipcheck.backend.core.RunFindingSink.Overflow;
import io.shipcheck.backend.core.RunFindingSink.Result;
import io.shipcheck.backend.core.RunFindingSink.Stored;
import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The sink of docs/module-interface.md: validation against the descriptor, sanitizing of file-derived text,
 * the canonical order and the cap per code.
 */
@Tag("unit")
class RunFindingSinkTest {

    private static final FindingCodeSpec PLAIN = new FindingCodeSpec("m.plain", Set.of(Severity.HIGH, Severity.LOW), List.of());
    private static final FindingCodeSpec TYPED = new FindingCodeSpec(
            "m.typed",
            Set.of(Severity.MEDIUM),
            List.of(
                    ParamSpec.required("count", ParamType.INTEGER),
                    ParamSpec.required("ratio", ParamType.NUMBER),
                    ParamSpec.required("flag", ParamType.BOOLEAN),
                    ParamSpec.requiredEnum("kind", "red", "blue"),
                    new ParamSpec("name", ParamType.STRING, false, List.of()),
                    new ParamSpec("tags", ParamType.STRING_LIST, false, List.of("a", "b")),
                    new ParamSpec("sizes", ParamType.INTEGER_LIST, false, List.of()),
                    new ParamSpec("weights", ParamType.NUMBER_LIST, false, List.of())));

    private static final FindingCodeSpec WIDE = new FindingCodeSpec(
            "m.wide",
            Set.of(Severity.LOW),
            List.of(
                    new ParamSpec("one", ParamType.STRING, false, List.of()),
                    new ParamSpec("two", ParamType.STRING, false, List.of()),
                    new ParamSpec("three", ParamType.STRING, false, List.of()),
                    new ParamSpec("four", ParamType.STRING, false, List.of())));

    private static RunFindingSink sink() {
        return new RunFindingSink(descriptor("m", PLAIN, TYPED, WIDE));
    }

    private static FindingDraft plain(String path, Integer line) {
        return new FindingDraft("m.plain", Severity.HIGH, Map.of(), path, line, null);
    }

    private static Map<String, Object> typedParams() {
        return Map.of("count", 3, "ratio", 0.5, "flag", true, "kind", "red");
    }

    // ---- a module's own code never runs under the lock ---------------------------------------------

    /** A params map whose methods block until released: the module's own code, which the sink must not wait for. */
    private static final class BlockingMap extends java.util.AbstractMap<String, Object> {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        @Override
        public Set<Map.Entry<String, Object>> entrySet() {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Set.of();
        }
    }

    private static final class BlockingList extends java.util.AbstractList<Object> {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);

        @Override
        public int size() {
            return 1;
        }

        @Override
        public Object get(int index) {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "a";
        }
    }

    @Test
    void givenAModuleThatBlocksInsideItsParamsMap_whenThePipelineClosesAndReadsTheSink_thenNeitherWaitsForTheModule() throws Exception {
        RunFindingSink sink = sink();
        sink.emit(plain("kept.txt", 1));
        BlockingMap hostile = new BlockingMap();
        Thread module = Thread.ofPlatform().daemon().start(() -> sink.emit(new FindingDraft("m.plain", Severity.HIGH, hostile, null, null, null)));
        try {
            assertTrue(hostile.entered.await(10, java.util.concurrent.TimeUnit.SECONDS));

            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
                sink.close();
                assertEquals(1, sink.result().findings().size());
            });
        } finally {
            hostile.release.countDown();
            module.join(10_000);
        }
        assertEquals(1, sink.result().findings().size(), "what the module finished after the close is ignored");
    }

    @Test
    void givenAModuleThatBlocksInsideAListParam_whenAnotherThreadEmitsAndTheSinkIsRead_thenNothingWaitsForTheBlockedOne() throws Exception {
        RunFindingSink sink = sink();
        BlockingList hostile = new BlockingList();
        Thread module = Thread.ofPlatform().daemon().start(() -> {
            try {
                sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, Map.of("count", 1, "ratio", 1.0, "flag", true, "kind", "red", "tags", hostile), null, null, null));
            } catch (InvalidFindingException expected) {
                // the module's list is "a", not one of the declared values: the finding is refused after it was released
            }
        });
        try {
            assertTrue(hostile.entered.await(10, java.util.concurrent.TimeUnit.SECONDS));

            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
                sink.emit(plain("other.txt", 2));
                assertEquals(1, sink.result().findings().size());
                sink.close();
            });
        } finally {
            hostile.release.countDown();
            module.join(10_000);
        }
    }

    // ---- validation ----------------------------------------------------------------------------

    @Test
    void givenADraftOfTheDescriptor_whenEmitted_thenItIsStoredWithItsFields() {
        RunFindingSink sink = sink();

        sink.emit(new FindingDraft("m.plain", Severity.LOW, Map.of(), "a/b.txt", 7, "excerpt"));

        assertEquals(
                List.of(new Stored("m.plain", Severity.LOW, Map.of(), "a/b.txt", 7, "excerpt")),
                sink.result().findings());
        assertEquals(List.of(), sink.result().overflows());
    }

    @Test
    void givenADraftThatBreaksTheDescriptor_whenEmitted_thenItIsRefused() {
        RunFindingSink sink = sink();
        List<FindingDraft> bad = List.of(
                new FindingDraft(null, Severity.HIGH, Map.of(), null, null, null),
                new FindingDraft("m.unknown", Severity.HIGH, Map.of(), null, null, null),
                new FindingDraft("m.plain", null, Map.of(), null, null, null),
                new FindingDraft("m.plain", Severity.CRITICAL, Map.of(), null, null, null),
                new FindingDraft("m.plain", Severity.HIGH, Map.of("extra", 1), null, null, null),
                new FindingDraft("m.plain", Severity.HIGH, Map.of(), null, 0, null),
                new FindingDraft("m.plain", Severity.HIGH, Map.of(), null, -3, null),
                new FindingDraft("m.plain", Severity.HIGH, Map.of(), null, null, "x".repeat(501)));

        for (FindingDraft draft : bad) {
            assertThrows(InvalidFindingException.class, () -> sink.emit(draft), draft.toString());
        }
        assertEquals(List.of(), sink.result().findings());
    }

    @Test
    void givenTheLimitsOfTheDraft_whenEmitted_thenTheExactLimitIsAcceptedAndOneMoreIsNot() {
        RunFindingSink sink = sink();

        assertDoesNotThrow(() -> sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "a".repeat(1024), 1, "x".repeat(500))));
        assertThrows(InvalidFindingException.class, () -> sink.emit(plain("a".repeat(1025), null)));
        // the limits count characters (code points), not UTF-16 units
        assertDoesNotThrow(() -> sink.emit(plain("\uD83D\uDE00".repeat(1024), null)));
        assertDoesNotThrow(() -> sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), null, null, "\uD83D\uDE00".repeat(500))));
    }

    @Test
    void givenAPathThatIsNotNormalized_whenEmitted_thenItIsRefused() {
        RunFindingSink sink = sink();

        for (String path : List.of("", "/abs", "./a", "a/./b", "a/../b", "..", "a//b", "a/", "a/b/.")) {
            assertThrows(InvalidFindingException.class, () -> sink.emit(plain(path, null)), path);
        }
        for (String path : List.of("a", "a/b", "dir with space/a.txt", "..a", "a..", ".hidden", "C:/x", "a\\b")) {
            assertDoesNotThrow(() -> sink.emit(plain(path, null)), path);
        }
    }

    @Test
    void givenParamsOfEveryType_whenEmitted_thenTheyAreStoredInACanonicalShape() {
        RunFindingSink sink = sink();
        Map<String, Object> params = new java.util.HashMap<>(typedParams());
        params.put("name", "n");
        params.put("tags", List.of("a", "b"));
        params.put("sizes", List.of(1, 2L, (short) 3, (byte) 4));
        params.put("weights", List.of(1, 2.5f, 3.5d));

        sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, params, null, null, null));

        Map<String, Object> stored = sink.result().findings().get(0).params();
        assertEquals(List.of("count", "flag", "kind", "name", "ratio", "sizes", "tags", "weights"), List.copyOf(stored.keySet()));
        assertEquals(3L, stored.get("count"));
        assertEquals(0.5d, stored.get("ratio"));
        assertEquals(List.of(1L, 2L, 3L, 4L), stored.get("sizes"));
        assertEquals(List.of(1L, 2.5d, 3.5d), stored.get("weights"));
    }

    @Test
    void givenAParamThatBreaksTheDescriptor_whenEmitted_thenItIsRefused() {
        RunFindingSink sink = sink();
        List<Map<String, Object>> bad = new ArrayList<>();
        bad.add(without(typedParams(), "count"));
        bad.add(with(typedParams(), "count", "3"));
        bad.add(with(typedParams(), "count", 3.5));
        bad.add(with(typedParams(), "ratio", "x"));
        bad.add(with(typedParams(), "ratio", Double.NaN));
        bad.add(with(typedParams(), "ratio", Double.POSITIVE_INFINITY));
        bad.add(with(typedParams(), "flag", "true"));
        bad.add(with(typedParams(), "kind", "green"));
        bad.add(with(typedParams(), "kind", 1));
        bad.add(with(typedParams(), "name", "x".repeat(1025)));
        bad.add(with(typedParams(), "name", 5));
        bad.add(with(typedParams(), "tags", "a"));
        bad.add(with(typedParams(), "tags", List.of("c")));
        bad.add(with(typedParams(), "tags", List.of(1)));
        bad.add(with(typedParams(), "sizes", List.of(1.5)));
        bad.add(with(typedParams(), "weights", List.of("x")));
        bad.add(with(typedParams(), "undeclared", 1));
        bad.add(with(typedParams(), "count", null));

        for (Map<String, Object> params : bad) {
            assertThrows(
                    InvalidFindingException.class,
                    () -> sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, params, null, null, null)),
                    params.toString());
        }
        assertEquals(List.of(), sink.result().findings());
    }

    @Test
    void givenAListParamAtAndOverTheItemLimit_whenEmitted_thenOneHundredItemsAreAcceptedAndMoreAreAModuleDefect() {
        RunFindingSink sink = sink();
        List<Long> hundred = new ArrayList<>(Collections.nCopies(100, 1L));
        List<Long> hundredAndOne = new ArrayList<>(Collections.nCopies(101, 1L));

        assertDoesNotThrow(() -> sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, with(typedParams(), "sizes", hundred), null, null, null)));
        InvalidFindingException tooMany = assertThrows(
                InvalidFindingException.class,
                () -> sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, with(typedParams(), "sizes", hundredAndOne), null, null, null)));

        assertTrue(tooMany.getMessage().contains("'sizes' has more than 100 items"), tooMany.getMessage());
        assertEquals(1, sink.result().findings().size());
        // the same limit holds for every list type
        for (String list : new String[] {"tags", "weights"}) {
            List<Object> items = new ArrayList<>(Collections.nCopies(101, list.equals("tags") ? "a" : 0.5));
            assertThrows(
                    InvalidFindingException.class,
                    () -> sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, with(typedParams(), list, items), null, null, null)),
                    list);
        }
    }

    /** Four strings that are within their own limit (1024 characters) and together are not: three-byte characters count as bytes. */
    private static Map<String, Object> wide(int lengthOfTheLastOne) {
        Map<String, Object> params = new java.util.HashMap<>();
        params.put("one", "€".repeat(1024));
        params.put("two", "€".repeat(1024));
        params.put("three", "a".repeat(1024));
        params.put("four", "a".repeat(lengthOfTheLastOne));
        return params;
    }

    private static int bytesOf(Map<String, Object> params) {
        return RunFindingSink.canonicalJson(params).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    @Test
    void givenParamsAtAndOverTheSizeLimit_whenEmitted_thenAtMost8192BytesOfCanonicalJsonAreAcceptedAndMoreAreAModuleDefect() {
        RunFindingSink sink = sink();
        int exactly = 8192 - bytesOf(wide(0));
        assertTrue(exactly > 0 && exactly <= 1024, "the fixture can reach the limit with a string within its own: " + exactly);
        assertEquals(8192, bytesOf(wide(exactly)));

        assertDoesNotThrow(() -> sink.emit(new FindingDraft("m.wide", Severity.LOW, wide(exactly), null, null, null)));
        InvalidFindingException tooBig = assertThrows(
                InvalidFindingException.class,
                () -> sink.emit(new FindingDraft("m.wide", Severity.LOW, wide(exactly + 1), null, null, null)));

        assertTrue(tooBig.getMessage().contains("params are longer than 8192 bytes (code m.wide)"), tooBig.getMessage());
        assertTrue(!tooBig.getMessage().contains("€"), "the message has no value");
        assertEquals(1, sink.result().findings().size(), "the finding over the limit is not stored");
    }

    @Test
    void givenAnInvalidFinding_whenTheExceptionIsRead_thenItNamesTheRuleAndNeverTheSubmittedValue() {
        RunFindingSink sink = sink();
        Map<String, Object> params = with(typedParams(), "name", "SECRET-VALUE".repeat(100));

        InvalidFindingException e = assertThrows(
                InvalidFindingException.class, () -> sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, params, null, null, null)));

        assertTrue(e.getMessage().contains("name"));
        assertTrue(!e.getMessage().contains("SECRET"));
    }

    // ---- sanitizing ----------------------------------------------------------------------------

    @Test
    void givenControlCharactersInFileDerivedText_whenEmitted_thenTheyBecomeTheReplacementCharacterAndBidiControlsStay() {
        RunFindingSink sink = sink();
        Map<String, Object> params = new java.util.HashMap<>(typedParams());
        params.put("name", "a\u0000b\u001Fc\u007Fd\u0085e");
        params.put("tags", List.of("a"));

        sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, params, null, null, null));
        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "dir\tname/\u202Efile\u0007.txt", 1, "line1\nline2\u202Ex\r"));

        // the finding without a path sorts first
        Stored typed = sink.result().findings().get(0);
        assertEquals("a\uFFFDb\uFFFDc\uFFFDd\uFFFDe", typed.params().get("name"));
        Stored plain = sink.result().findings().get(1);
        assertEquals("dir\uFFFDname/\u202Efile\uFFFD.txt", plain.path());
        assertEquals("line1\uFFFDline2\u202Ex\uFFFD", plain.excerpt());
    }

    @Test
    void givenListsOfStringsWithControls_whenEmitted_thenEveryItemIsSanitized() {
        FindingCodeSpec open = new FindingCodeSpec("m.open", Set.of(Severity.INFO), List.of(new ParamSpec("names", ParamType.STRING_LIST, true, List.of())));
        RunFindingSink sink = new RunFindingSink(descriptor("m", open));

        sink.emit(new FindingDraft("m.open", Severity.INFO, Map.of("names", List.of("a\u0001", "b")), null, null, null));

        assertEquals(List.of("a\uFFFD", "b"), sink.result().findings().get(0).params().get("names"));
    }

    // ---- canonical order and the cap -----------------------------------------------------------

    @Test
    void givenFindingsEmittedInAnyOrder_whenTheResultIsTaken_thenItIsInCanonicalOrderPathLineCodeParams() {
        FindingCodeSpec second = new FindingCodeSpec("m.second", Set.of(Severity.HIGH), List.of(ParamSpec.required("n", ParamType.INTEGER)));
        RunFindingSink sink = new RunFindingSink(descriptor("m", PLAIN, second));
        sink.emit(new FindingDraft("m.second", Severity.HIGH, Map.of("n", 2), "b", 1, null));
        sink.emit(new FindingDraft("m.second", Severity.HIGH, Map.of("n", 10), "a", 5, null));
        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "a", 5, null));
        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "a", null, null));
        sink.emit(new FindingDraft("m.second", Severity.HIGH, Map.of("n", 2), null, null, null));
        sink.emit(new FindingDraft("m.second", Severity.HIGH, Map.of("n", 2), "a", 5, null));
        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "B", 1, null));

        List<String> order = sink.result().findings().stream()
                .map(f -> f.path() + ":" + f.line() + ":" + f.code() + ":" + f.params())
                .toList();

        assertEquals(
                List.of(
                        "null:null:m.second:{n=2}",
                        "B:1:m.plain:{}",
                        "a:null:m.plain:{}",
                        "a:5:m.plain:{}",
                        "a:5:m.second:{n=10}",
                        "a:5:m.second:{n=2}",
                        "b:1:m.second:{n=2}"),
                order,
                "a missing path and line sort first; the params are compared as JSON text: 10 before 2");
    }

    @Test
    void givenSupplementaryCharacters_whenOrdered_thenTheOrderIsByCodePointNotByUtf16Unit() {
        RunFindingSink sink = sink();
        sink.emit(plain("\uD83D\uDE00", null)); // U+1F600, two UTF-16 units that start with 0xD83D
        sink.emit(plain("\uFF21", null)); // U+FF21, one unit, above 0xD83D

        List<String> paths = sink.result().findings().stream().map(Stored::path).toList();

        assertEquals(List.of("\uFF21", "\uD83D\uDE00"), paths, "U+FF21 sorts before U+1F600 by code point");
        assertTrue("\uD83D\uDE00".compareTo("\uFF21") < 0, "String.compareTo would say the opposite");
    }

    @Test
    void givenMoreFindingsThanTheCap_whenTheResultIsTaken_thenTheSmallestKeysAreKeptWhateverTheEmissionOrder() {
        List<Integer> numbers = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            numbers.add(i);
        }
        List<List<Integer>> orders = List.of(numbers, reversed(numbers), shuffled(numbers, 1), shuffled(numbers, 2));
        List<Result> results = new ArrayList<>();
        for (List<Integer> order : orders) {
            RunFindingSink capped = new RunFindingSink(descriptor("m", PLAIN), 10);
            order.forEach(i -> capped.emit(plain(String.format("f%02d", i), null)));
            results.add(capped.result());
        }

        for (Result result : results) {
            assertEquals(results.get(0), result, "the cap does not depend on the order of emission");
            assertEquals(10, result.findings().size());
            assertEquals("f00", result.findings().get(0).path());
            assertEquals("f09", result.findings().get(9).path());
            assertEquals(List.of(new Overflow("m.plain", 10, 15)), result.overflows());
        }
    }

    @Test
    void givenTheCapOfTheContract_whenOneMoreThanTheCapIsEmitted_thenOneIsDropped() {
        RunFindingSink sink = sink();

        for (int i = 0; i < RunFindingSink.KEPT_PER_CODE + 1; i++) {
            sink.emit(plain(String.format("f%05d", i), null));
        }

        assertEquals(1000, RunFindingSink.KEPT_PER_CODE);
        assertEquals(1000, sink.result().findings().size());
        assertEquals(List.of(new Overflow("m.plain", 1000, 1)), sink.result().overflows());
        assertEquals("f00999", sink.result().findings().get(999).path());
    }

    @Test
    void givenFindingsWithEqualKeysAtTheCap_whenKept_thenTheFirstEmittedStay() {
        RunFindingSink sink = new RunFindingSink(descriptor("m", PLAIN), 2);
        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "a", 1, "first"));
        sink.emit(new FindingDraft("m.plain", Severity.LOW, Map.of(), "a", 1, "second"));
        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "a", 1, "third"));

        assertEquals(List.of("first", "second"), sink.result().findings().stream().map(Stored::excerpt).toList());
        assertEquals(List.of(new Overflow("m.plain", 2, 1)), sink.result().overflows());
    }

    @Test
    void givenSeveralCodesOverTheCap_whenTheResultIsTaken_thenTheOverflowsAreOrderedByCode() {
        FindingCodeSpec other = new FindingCodeSpec("m.a_other", Set.of(Severity.HIGH), List.of());
        RunFindingSink sink = new RunFindingSink(descriptor("m", PLAIN, other), 1);
        for (int i = 0; i < 3; i++) {
            sink.emit(plain("a" + i, null));
            sink.emit(new FindingDraft("m.a_other", Severity.HIGH, Map.of(), "a" + i, null, null));
        }

        assertEquals(List.of(new Overflow("m.a_other", 1, 2), new Overflow("m.plain", 1, 2)), sink.result().overflows());
        assertEquals(2, sink.result().findings().size());
    }

    @Test
    void givenAClosedSink_whenAModuleEmitsLate_thenItIsIgnoredEvenIfInvalid() {
        RunFindingSink sink = sink();
        sink.emit(plain("a", null));

        sink.close();
        sink.emit(plain("b", null));
        sink.emit(new FindingDraft("not.declared", Severity.HIGH, Map.of(), null, null, null));

        assertEquals(1, sink.result().findings().size());
        assertNull(sink.result().findings().get(0).line());
    }

    @Test
    void givenParamsWithSpecialCharacters_whenTheCanonicalJsonIsMade_thenItIsEscapedAndSorted() {
        assertEquals(
                "{\"a\":\"q\\\"b\\\\c\\u0001\",\"b\":[1,2],\"c\":true}",
                RunFindingSink.canonicalJson(Map.of("c", true, "b", List.of(1, 2), "a", "q\"b\\c\u0001")));
        assertEquals("{}", RunFindingSink.canonicalJson(Map.of()));
    }

    // ---- lone surrogates (follow-up F11b) ------------------------------------------------------

    @Test
    void givenALoneSurrogateInAPathExcerptOrStringParam_whenEmitted_thenItIsReplacedLikeAControl() {
        RunFindingSink sink = sink();
        String lonely = "a\uD800b\uDC00c";

        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "dir/" + lonely + ".txt", 1, "x" + lonely));
        Map<String, Object> params = new java.util.HashMap<>(typedParams());
        params.put("name", lonely);
        params.put("tags", List.of("a"));
        sink.emit(new FindingDraft("m.typed", Severity.MEDIUM, params, null, null, null));

        Stored plain = sink.result().findings().stream().filter(f -> f.code().equals("m.plain")).findFirst().orElseThrow();
        Stored typed = sink.result().findings().stream().filter(f -> f.code().equals("m.typed")).findFirst().orElseThrow();
        assertEquals("dir/a�b�c.txt", plain.path());
        assertEquals("xa�b�c", plain.excerpt());
        assertEquals("a�b�c", typed.params().get("name"));
    }

    @Test
    void givenAPairOfSurrogates_whenEmitted_thenTheSupplementaryCharacterIsKept() {
        RunFindingSink sink = sink();

        sink.emit(new FindingDraft("m.plain", Severity.HIGH, Map.of(), "dir/😀.txt", null, "😀"));

        assertEquals("dir/😀.txt", sink.result().findings().get(0).path());
        assertEquals("😀", sink.result().findings().get(0).excerpt());
    }

    @Test
    void givenTextWithSurrogates_whenCleaned_thenOnlyTheLoneOnesChange() {
        assertEquals("�", Text.replaceControls("\uD800"));
        assertEquals("�😀�", Text.replaceControls("\uDC00😀\uD800"));
        assertEquals("ok", Text.replaceControls("ok"));
        assertTrue(Text.isWellFormed("😀"));
        assertTrue(!Text.isWellFormed("\uD83D"));
        assertEquals("ab", Text.truncate("abcd", 2));
        assertEquals("😀", Text.truncate("😀😀", 1), "never half of a pair");
        assertEquals("abc", Text.truncate("abc", 5));
    }

    // ---- the sink of the core's own findings ---------------------------------------------------

    private static RunFindingSink core() {
        return RunFindingSink.forIngestion(new CoreModule().descriptor());
    }

    private static FindingDraft skipped(String path) {
        return new FindingDraft(
                CoreModule.ENTRY_SKIPPED, Severity.MEDIUM, Map.of("skipReason", "invalid_name"), path, null, null);
    }

    @Test
    void givenTheNameOfAnEntryThatIsNotInTheInventory_whenEmitted_thenItNeedNotBeANormalizedPath() {
        RunFindingSink sink = core();

        sink.emit(skipped("a//b"));
        sink.emit(skipped("dir./CON"));
        sink.emit(skipped("./x"));
        sink.emit(skipped("a\\b\u0001c"));

        assertEquals(
                List.of("./x", "a//b", "a\\b�c", "dir./CON"),
                sink.result().findings().stream().map(Stored::path).toList());
    }

    @Test
    void givenAnAbsoluteOrClimbingName_whenEmittedByTheCore_thenItIsRefused() {
        RunFindingSink sink = core();

        assertThrows(InvalidFindingException.class, () -> sink.emit(skipped("/etc/passwd")));
        assertThrows(InvalidFindingException.class, () -> sink.emit(skipped("a/../b")));
        assertThrows(InvalidFindingException.class, () -> sink.emit(skipped("..")));
        assertDoesNotThrow(() -> sink.emit(skipped(null)));
        assertDoesNotThrow(() -> sink.emit(skipped("..a/b..")));
    }

    @Test
    void givenAVeryLongName_whenEmittedByTheCore_thenItIsCutAt1024CodePointsNotRefused() {
        RunFindingSink sink = core();

        sink.emit(skipped("x".repeat(1500)));
        sink.emit(skipped("😀".repeat(1100)));

        List<String> paths = sink.result().findings().stream().map(Stored::path).toList();
        assertEquals(2, paths.size());
        assertTrue(paths.stream().allMatch(path -> Text.length(path) == 1024));
    }

    @Test
    void givenAModuleSink_whenALongPathIsEmitted_thenItIsStillRefusedNotCut() {
        RunFindingSink sink = sink();

        assertThrows(InvalidFindingException.class, () -> sink.emit(plain("x".repeat(1025), null)));
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static Map<String, Object> with(Map<String, Object> base, String key, Object value) {
        Map<String, Object> copy = new java.util.HashMap<>(base);
        copy.put(key, value);
        return copy;
    }

    private static Map<String, Object> without(Map<String, Object> base, String key) {
        Map<String, Object> copy = new java.util.HashMap<>(base);
        copy.remove(key);
        return copy;
    }

    private static List<Integer> reversed(List<Integer> list) {
        List<Integer> copy = new ArrayList<>(list);
        Collections.reverse(copy);
        return copy;
    }

    private static List<Integer> shuffled(List<Integer> list, long seed) {
        List<Integer> copy = new ArrayList<>(list);
        Collections.shuffle(copy, new Random(seed));
        return copy;
    }
}
