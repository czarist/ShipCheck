package io.shipcheck.backend.modules.performance_budget;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.performance_budget.Capture.Budget;
import io.shipcheck.backend.modules.performance_budget.Capture.BudgetEntry;
import io.shipcheck.backend.modules.performance_budget.Capture.Frames;
import io.shipcheck.backend.modules.performance_budget.Capture.Markers;
import io.shipcheck.backend.modules.performance_budget.Capture.Metric;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and validates a capture (docs/performance-budget.md, 2): the bytes become a {@link Capture}, or a list of
 * problems and none of the document is used. It never builds a tree of untrusted size and never opens anything the
 * document names.
 *
 * <p>Steps, in the order of 2.9. First the whole document is read once for the token-level rules ({@link SafeJson}:
 * encoding, syntax, size, depth, string length, duplicate names, and the length of a number inside an {@code x-} member)
 * and {@code format} and {@code formatVersion} are looked at before anything else; the first problem of these ends the
 * read with one problem. Then the structure is validated in document order (the labels, the scenes, the metrics and the
 * budget; the rows of {@code markers} and {@code frames} are only counted), then the rows of {@code markers} and of
 * {@code frames} (a row can only be checked once the scenes and the metrics are known, whatever the order of the
 * members). At most {@value #MAX_PROBLEMS} problems are kept, then a {@code more_problems} marker.
 */
final class CaptureReader {

    static final String FILE_SUFFIX = ".perf-capture.json";
    static final String FORMAT = "shipcheck.perf-capture";

    /** The largest capture (8 MiB, the manifest's limit). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_SCENES = 32;
    static final int MAX_MARKERS = 10_000;
    static final int MAX_FRAMES = 250_000;

    static final int MAX_POINTER = 128;
    private static final int MAX_LABEL = 120;
    private static final int MAX_X_NUMBER = 1000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final long MAX_FRAME_TIME_US = 60_000_000L;
    private static final long MAX_DRAW_CALLS = 100_000_000L;
    private static final long MAX_MEMORY_BYTES = (1L << 40) - 1;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);
    private static final Pattern TOKEN = Pattern.compile("^[a-z][a-z0-9_]{0,31}$");
    private static final Pattern INTEGER = Pattern.compile("^(0|[1-9][0-9]*)$");

    /** One thing wrong with the capture; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(CaptureProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid capture, or at least one problem. */
    record Result(Capture capture, List<Problem> problems) {

        boolean valid() {
            return capture != null;
        }
    }

    private CaptureReader() {}

    /** Events (tokens) between two looks at the stop request (docs/performance-budget.md, 2.8). */
    static final int CHECK_EVERY_EVENTS = 8192;

    /** The stop request seen from inside a reading, which cannot throw a checked exception; {@link #read} unwraps it. */
    private static final class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Cancelled(InterruptedException cause) {
            super("the run was asked to stop", cause, false, false);
        }
    }

    /** @param bytes the content of the capture, at most {@link #MAX_BYTES}; no stop request is looked at */
    static Result read(byte[] bytes) {
        try {
            return read(bytes, () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException("a reading that cannot be cancelled was interrupted", e);
        }
    }

    /**
     * @param bytes the content of the capture, at most {@link #MAX_BYTES}
     * @param cancellation looked at every {@value #CHECK_EVERY_EVENTS} tokens, in every reading
     * @throws InterruptedException the run was asked to stop
     */
    static Result read(byte[] bytes, Cancellation cancellation) throws InterruptedException {
        Problem first;
        try {
            first = scan(bytes, cancellation);
        } catch (JsonException e) {
            return invalid(tokenProblem(e));
        }
        if (first != null) {
            return invalid(first);
        }
        try {
            return new Validator(bytes, cancellation).run();
        } catch (Cancelled e) {
            throw (InterruptedException) e.getCause();
        }
    }

    private static Result invalid(Problem problem) {
        return new Result(null, List.of(problem));
    }

    private static Problem tokenProblem(JsonException e) {
        return switch (e.problem()) {
            case SYNTAX -> new Problem(CaptureProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(CaptureProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(CaptureProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(CaptureProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(CaptureProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(CaptureProblem.DUPLICATE_KEY, e.pointer(), 0);
        };
    }

    // ---- the first reading: token level, then format and formatVersion -------------------------------

    private static Problem scan(byte[] bytes, Cancellation cancellation) throws JsonException, InterruptedException {
        long tokens = 0;
        Event rootValue = null;
        Event format = null;
        Event version = null;
        int depth = 0;
        // an x- member is skipped unread: only the length of a number in it is a rule (token level)
        boolean xValueNext = false;
        int xBase = -1;
        try (SafeJson.Reader reader = SafeJson.open(bytes, LIMITS)) {
            Event event;
            boolean nameAtRoot = false;
            String rootName = null;
            while ((event = reader.next()) != null) {
                if (++tokens % CHECK_EVERY_EVENTS == 0) {
                    cancellation.throwIfCancelled();
                }
                if (rootValue == null) {
                    rootValue = event;
                }
                switch (event.kind()) {
                    case NAME -> {
                        nameAtRoot = depth == 1;
                        rootName = event.text();
                        if (xBase < 0 && event.text().startsWith("x-")) {
                            xValueNext = true;
                        }
                        continue;
                    }
                    case START_OBJECT, START_ARRAY -> {
                        if (xValueNext) {
                            xBase = depth;
                            xValueNext = false;
                        }
                        depth++;
                    }
                    case END_OBJECT, END_ARRAY -> {
                        depth--;
                        if (xBase >= 0 && depth == xBase) {
                            xBase = -1;
                        }
                    }
                    default -> {
                        if (event.kind() == Kind.NUMBER && (xValueNext || xBase >= 0) && event.text().length() > MAX_X_NUMBER) {
                            throw new JsonException(SafeJson.Problem.TOO_LONG, 0, "");
                        }
                        xValueNext = false;
                    }
                }
                if (nameAtRoot) {
                    if ("format".equals(rootName)) {
                        format = event;
                    } else if ("formatVersion".equals(rootName)) {
                        version = event;
                    }
                    nameAtRoot = false;
                }
            }
        }
        if (rootValue == null || rootValue.kind() != Kind.START_OBJECT) {
            return new Problem(CaptureProblem.WRONG_TYPE, "", 0);
        }
        if (format == null) {
            return new Problem(CaptureProblem.MISSING_MEMBER, "/format", 0);
        }
        if (format.kind() != Kind.STRING) {
            return new Problem(CaptureProblem.WRONG_TYPE, "/format", 0);
        }
        if (!FORMAT.equals(format.text())) {
            return new Problem(CaptureProblem.INVALID_VALUE, "/format", 0);
        }
        if (version == null) {
            return new Problem(CaptureProblem.MISSING_MEMBER, "/formatVersion", 0);
        }
        if (version.kind() != Kind.NUMBER) {
            return new Problem(CaptureProblem.WRONG_TYPE, "/formatVersion", 0);
        }
        Long number = integer(version.text());
        if (number == null) {
            return new Problem(CaptureProblem.INVALID_VALUE, "/formatVersion", 0);
        }
        if (number != 1) {
            return new Problem(CaptureProblem.UNSUPPORTED_VERSION, "/formatVersion", 0);
        }
        return null;
    }

    /**
     * The value of a non-negative integer written as digits (docs/performance-budget.md, 2.1: no sign, fraction, exponent
     * or leading zero), no longer than 16 characters, at most 2^53 - 1; else null.
     */
    static Long integer(String text) {
        if (text.length() > 16 || !INTEGER.matcher(text).matches()) {
            return null;
        }
        long value = Long.parseLong(text);
        return value > MAX_SAFE_INTEGER ? null : value;
    }

    /** At most {@value #MAX_POINTER} code points, never half of a surrogate pair. */
    static String cut(String pointer) {
        if (pointer.codePointCount(0, pointer.length()) <= MAX_POINTER) {
            return pointer;
        }
        return pointer.substring(0, pointer.offsetByCodePoints(0, MAX_POINTER));
    }

    // ---- the second and the third reading: the structure, then the rows ------------------------------

    /** Ends the read once the twenty-first problem is known. */
    private static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stop() {
            super("enough problems", null, false, false);
        }
    }

    /** The problems of one reading, at most {@value #MAX_PROBLEMS} and a flag for more. */
    private static final class Problems {
        final List<Problem> list = new ArrayList<>();
        boolean more;

        void add(CaptureProblem problem, String pointer) {
            if (list.size() >= MAX_PROBLEMS) {
                more = true;
                throw new Stop();
            }
            list.add(new Problem(problem, pointer, 0));
        }
    }

    /** An entry of {@code budget.scenes} that waits for the scene ids to be known. */
    private record PendingEntry(String id, String idPointer, BudgetEntry entry) {}

    /** What reads one row of an array; returns the time that the next row is compared with. */
    private interface RowReader {
        long row(Event item, long previous);
    }

    private static final class Validator {

        private final byte[] bytes;
        private final Problems main = new Problems();
        /** Where {@link #problem} writes: the main list, and the list of an array while its rows are read. */
        private Problems problems = main;
        private SafeJson.Reader reader;

        private String name;
        private String engine;
        private String hardware;

        private boolean scenesSeen;
        /** The number of items of {@code scenes} (at most 32), or -1 when it is not an array. */
        private int sceneCount = -1;
        private boolean scenesClean;
        private final List<String> scenes = new ArrayList<>();
        private final Set<String> sceneIds = new HashSet<>();

        private boolean metricsOk = true;
        private final List<Metric> metrics = new ArrayList<>();

        private BudgetEntry budgetDefault;
        private final List<PendingEntry> pending = new ArrayList<>();
        private final Map<Integer, BudgetEntry> budgetScenes = new HashMap<>();

        private boolean markersSeen;
        private boolean framesSeen;
        /** The rows of each array (-1: it is not an array). */
        private long markerRows = -1;
        private long frameRows = -1;
        private boolean stored = true;
        private final Markers markers = new Markers();
        private final Frames frames = new Frames();

        private final Cancellation cancellation;
        private long pulled;

        Validator(byte[] bytes, Cancellation cancellation) {
            this.bytes = bytes;
            this.cancellation = cancellation;
        }

        Result run() {
            try {
                structure();
            } catch (Stop stop) {
                return finish();
            }
            Problems markerProblems = new Problems();
            Problems frameProblems = new Problems();
            readRows(markerProblems, frameProblems);
            if (append(markerProblems)) {
                append(frameProblems);
            }
            return finish();
        }

        /** The problems of one array after the ones already kept; false once there are more than are reported. */
        private boolean append(Problems from) {
            for (Problem problem : from.list) {
                if (main.list.size() >= MAX_PROBLEMS) {
                    main.more = true;
                    return false;
                }
                main.list.add(problem);
            }
            if (from.more) {
                main.more = true;
                return false;
            }
            return true;
        }

        private Result finish() {
            if (main.more) {
                main.list.add(new Problem(CaptureProblem.MORE_PROBLEMS, "", 0));
            }
            if (!main.list.isEmpty()) {
                return new Result(null, List.copyOf(main.list));
            }
            Budget budget = budgetDefault == null && budgetScenes.isEmpty()
                    ? Budget.NONE
                    : new Budget(budgetDefault, Map.copyOf(budgetScenes));
            return new Result(
                    new Capture(name, engine, hardware, List.copyOf(scenes), List.copyOf(metrics), budget, markers, frames),
                    List.of());
        }

        // ---- plumbing ----------------------------------------------------------------------------

        private Event pull() {
            if (++pulled % CHECK_EVERY_EVENTS == 0) {
                try {
                    cancellation.throwIfCancelled();
                } catch (InterruptedException e) {
                    throw new Cancelled(e);
                }
            }
            try {
                Event event = reader.next();
                if (event == null) {
                    throw new IllegalStateException("the document ended early on a later reading");
                }
                return event;
            } catch (JsonException e) {
                throw new IllegalStateException("the document changed between two readings of it");
            }
        }

        private void problem(CaptureProblem problem, String pointer) {
            problems.add(problem, pointer);
        }

        /** Skips the value that begins with {@code first} (already pulled). */
        private void skip(Event first) {
            if (first.kind() != Kind.START_OBJECT && first.kind() != Kind.START_ARRAY) {
                return;
            }
            skipToEnd();
        }

        private void skipToEnd() {
            int depth = 1;
            while (depth > 0) {
                switch (pull().kind()) {
                    case START_OBJECT, START_ARRAY -> depth++;
                    case END_OBJECT, END_ARRAY -> depth--;
                    default -> {}
                }
            }
        }

        private static boolean hasControl(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (Character.getType(text.charAt(i)) == Character.CONTROL) {
                    return true;
                }
            }
            return false;
        }

        /** A string of 1 to 120 code points without a control character; null (and a problem) otherwise. */
        private String label(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String text = value.text();
            int length = text.codePointCount(0, text.length());
            if (hasControl(text) || length < 1 || length > MAX_LABEL) {
                problem(CaptureProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return text;
        }

        /**
         * An integer member of a budget entry, in {@code min} to {@code max}; null (and a problem) otherwise. The value is
         * a number, never a structure that is read further.
         */
        private Integer bounded(Event value, long min, long max) {
            if (value.kind() != Kind.NUMBER) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            Long number = integer(value.text());
            if (number == null || number < min || number > max) {
                problem(CaptureProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return (int) (long) number;
        }

        // ---- the structure -----------------------------------------------------------------------

        private void structure() {
            try (SafeJson.Reader opened = SafeJson.open(bytes, LIMITS)) {
                reader = opened;
                top();
            } catch (JsonException e) {
                throw new IllegalStateException("the document changed between two readings of it");
            } finally {
                reader = null; // a closed reader must not keep the decoded text alive during the next reading
            }
        }

        private void top() {
            pull(); // START_OBJECT: the first reading checked it
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event value = pull();
                switch (member.text()) {
                    case "format", "formatVersion" -> skip(value);
                    case "capture" -> capture(value);
                    case "scenes" -> {
                        scenesSeen = true;
                        scenes(value);
                    }
                    case "metrics" -> metrics(value);
                    case "budget" -> budget(value);
                    case "markers" -> {
                        markersSeen = true;
                        markerRows = count(value);
                    }
                    case "frames" -> {
                        framesSeen = true;
                        frameRows = count(value);
                    }
                    default -> unknown(member, value);
                }
            }
            if (!scenesSeen) {
                problem(CaptureProblem.MISSING_MEMBER, "/scenes");
            } else if (sceneCount > 1) {
                // only a capture of exactly one scene may leave out the markers (2.4)
                if (!markersSeen) {
                    problem(CaptureProblem.MISSING_MEMBER, "/markers");
                } else if (markerRows == 0) {
                    problem(CaptureProblem.INVALID_VALUE, "/markers");
                }
            }
            if (!framesSeen) {
                problem(CaptureProblem.MISSING_MEMBER, "/frames");
            }
            resolveBudgetIds();
            if (markerRows > MAX_MARKERS) {
                problem(CaptureProblem.TOO_MANY_ITEMS, "/markers");
            }
            if (frameRows > MAX_FRAMES) {
                problem(CaptureProblem.TOO_MANY_ITEMS, "/frames");
            }
        }

        /** A member that is not part of the format: an {@code x-} member is skipped, any other is a problem. */
        private void unknown(Event member, Event value) {
            if (!member.text().startsWith("x-")) {
                problem(CaptureProblem.UNKNOWN_MEMBER, member.pointer());
            }
            skip(value);
        }

        /** The number of rows of an array that is only counted here; -1 (and a problem) when it is not an array. */
        private long count(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return -1;
            }
            long rows = 0;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return rows;
                }
                rows++;
                skip(item);
            }
        }

        private void capture(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "name" -> name = label(content);
                    case "engine" -> engine = label(content);
                    case "hardware" -> hardware = label(content);
                    default -> unknown(member, content);
                }
            }
        }

        /** The scene ids (2.4): 1 to 32, each a token, none twice. */
        private void scenes(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            scenesClean = true;
            int index = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (index >= MAX_SCENES) {
                    if (!overflow) {
                        problem(CaptureProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                        scenesClean = false;
                    }
                    skip(item);
                    continue;
                }
                index++;
                scene(item);
            }
            sceneCount = index;
            if (index == 0) {
                problem(CaptureProblem.INVALID_VALUE, value.pointer());
                scenesClean = false;
            }
        }

        private void scene(Event item) {
            if (item.kind() != Kind.STRING) {
                problem(CaptureProblem.WRONG_TYPE, item.pointer());
                skip(item);
                scenesClean = false;
                scenes.add("");
                return;
            }
            if (!TOKEN.matcher(item.text()).matches()) {
                problem(CaptureProblem.INVALID_VALUE, item.pointer());
                scenesClean = false;
                scenes.add("");
                return;
            }
            if (!sceneIds.add(item.text())) {
                problem(CaptureProblem.DUPLICATE_NAME, item.pointer());
                scenesClean = false;
            }
            scenes.add(item.text());
        }

        /** The optional columns (2.5): {@code drawCalls} and {@code memoryBytes}, each at most once. */
        private void metrics(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                metricsOk = false;
                return;
            }
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (item.kind() != Kind.STRING) {
                    problem(CaptureProblem.WRONG_TYPE, item.pointer());
                    skip(item);
                    metricsOk = false;
                    continue;
                }
                Metric metric = Metric.fromWire(item.text());
                if (metric == null) {
                    problem(CaptureProblem.INVALID_VALUE, item.pointer());
                    metricsOk = false;
                } else if (metrics.contains(metric)) {
                    problem(CaptureProblem.DUPLICATE_NAME, item.pointer());
                    metricsOk = false;
                } else {
                    metrics.add(metric);
                }
            }
        }

        // ---- the budget (section 3) -------------------------------------------------------------------

        private void budget(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    return;
                }
                Event content = pull();
                switch (member.text()) {
                    case "default" -> {
                        if (content.kind() != Kind.START_OBJECT) {
                            problem(CaptureProblem.WRONG_TYPE, content.pointer());
                            skip(content);
                        } else {
                            budgetDefault = entry(content, null);
                        }
                    }
                    case "scenes" -> budgetScenes(content);
                    default -> unknown(member, content);
                }
            }
        }

        private void budgetScenes(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(CaptureProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            int index = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (index >= MAX_SCENES) {
                    if (!overflow) {
                        problem(CaptureProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                index++;
                if (item.kind() != Kind.START_OBJECT) {
                    problem(CaptureProblem.WRONG_TYPE, item.pointer());
                    skip(item);
                    continue;
                }
                String[] id = new String[2];
                BudgetEntry entry = entry(item, id);
                if (id[0] == null && id[1] == null) {
                    problem(CaptureProblem.MISSING_MEMBER, item.pointer() + "/id");
                }
                pending.add(new PendingEntry(id[0], id[1], entry));
            }
        }

        /**
         * One budget entry (3.2), its START_OBJECT already pulled. {@code id} is null for {@code budget.default}; for an
         * entry of {@code budget.scenes} it receives the id and its pointer ({@code id[0]} stays null for a value that is
         * not a string, and {@code id[1]} is then null as well when the member is missing).
         */
        private BudgetEntry entry(Event start, String[] id) {
            Integer minFps = null;
            Integer sustainMs = null;
            Integer spikeMs = null;
            Integer maxSpikes = null;
            Integer maxDrawCalls = null;
            Integer maxMemoryMiB = null;
            Integer maxGrowth = null;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "minFps" -> minFps = bounded(content, 1, 1000);
                    case "sustainMs" -> sustainMs = bounded(content, 0, 600_000);
                    case "spikeMs" -> spikeMs = bounded(content, 1, 60_000);
                    case "maxSpikes" -> maxSpikes = bounded(content, 0, 1_000_000);
                    case "maxDrawCalls" -> maxDrawCalls = bounded(content, 1, MAX_DRAW_CALLS);
                    case "maxMemoryMiB" -> maxMemoryMiB = bounded(content, 1, 1_048_576);
                    case "maxMemoryGrowthMiBPerMin" -> maxGrowth = bounded(content, 1, 1_048_576);
                    case "id" -> {
                        if (id == null) {
                            unknown(member, content);
                        } else if (content.kind() == Kind.STRING) {
                            id[0] = content.text();
                            id[1] = content.pointer();
                        } else {
                            problem(CaptureProblem.WRONG_TYPE, content.pointer());
                            skip(content);
                            id[1] = content.pointer();
                        }
                    }
                    default -> unknown(member, content);
                }
            }
            return new BudgetEntry(minFps, sustainMs, spikeMs, maxSpikes, maxDrawCalls, maxMemoryMiB, maxGrowth);
        }

        /**
         * A budget entry names a declared scene, once (3.2): a typo is {@code invalid_reference} so that it never
         * silently disables a budget. Without a clean list of scenes there is nothing to compare with.
         */
        private void resolveBudgetIds() {
            Set<String> seen = new HashSet<>();
            for (PendingEntry waiting : pending) {
                if (waiting.id() == null) {
                    continue;
                }
                if (!seen.add(waiting.id())) {
                    problem(CaptureProblem.DUPLICATE_NAME, waiting.idPointer());
                } else if (scenesClean) {
                    int index = scenes.indexOf(waiting.id());
                    if (index < 0) {
                        problem(CaptureProblem.INVALID_REFERENCE, waiting.idPointer());
                    } else {
                        budgetScenes.put(index, waiting.entry());
                    }
                }
            }
        }

        // ---- the rows ----------------------------------------------------------------------------

        private void readRows(Problems markerProblems, Problems frameProblems) {
            stored = main.list.isEmpty();
            long markerBudget = Math.min(Math.max(markerRows, 0), MAX_MARKERS);
            long frameBudget = Math.min(Math.max(frameRows, 0), MAX_FRAMES);
            if (stored) {
                markers.allocate((int) markerBudget);
                frames.allocate((int) frameBudget, metrics.contains(Metric.DRAW_CALLS), metrics.contains(Metric.MEMORY_BYTES));
            }
            try (SafeJson.Reader opened = SafeJson.open(bytes, LIMITS)) {
                reader = opened;
                pull(); // START_OBJECT
                while (true) {
                    Event member = pull();
                    if (member.kind() == Kind.END_OBJECT) {
                        break;
                    }
                    Event value = pull();
                    if (value.kind() == Kind.START_ARRAY && member.text().equals("markers")) {
                        rows(markerProblems, markerBudget, this::markerRow);
                    } else if (value.kind() == Kind.START_ARRAY && member.text().equals("frames")) {
                        rows(frameProblems, frameBudget, this::frameRow);
                    } else {
                        skip(value);
                    }
                }
            } catch (JsonException e) {
                throw new IllegalStateException("the document changed between two readings of it");
            } finally {
                reader = null;
            }
        }

        /** The rows of one array (its START_ARRAY has been pulled); at most {@code budget} are looked at. */
        private void rows(Problems into, long budget, RowReader reading) {
            problems = into;
            long previous = -1;
            long seen = 0;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (seen >= budget) {
                    skip(item);
                    continue;
                }
                seen++;
                try {
                    previous = reading.row(item, previous);
                } catch (Stop stop) {
                    // this array has more problems than are reported: the rest of it is not looked at
                    skipToEnd();
                    return;
                }
            }
        }

        /**
         * The cells of a row that is an array (up to {@code wanted} of them kept, in order, nested values skipped) and
         * how many it has; null, after a problem, when the row is not an array.
         */
        private Event[] cells(Event item, int wanted, int[] length) {
            if (item.kind() != Kind.START_ARRAY) {
                skip(item);
                problem(CaptureProblem.WRONG_TYPE, item.pointer());
                return null;
            }
            Event[] cells = new Event[wanted];
            int count = 0;
            while (true) {
                Event cell = pull();
                if (cell.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (count < wanted) {
                    cells[count] = cell;
                }
                count++;
                skip(cell);
            }
            length[0] = count;
            return cells;
        }

        /** True when every kept cell is a number; a cell that is not is a {@code wrong_type} problem. */
        private boolean numbers(Event[] cells, int length) {
            boolean good = true;
            for (int i = 0; i < Math.min(length, cells.length); i++) {
                if (cells[i].kind() != Kind.NUMBER) {
                    problem(CaptureProblem.WRONG_TYPE, cells[i].pointer());
                    good = false;
                }
            }
            return good;
        }

        /** A marker {@code [t, s]} (2.4). */
        private long markerRow(Event item, long previous) {
            int[] length = new int[1];
            Event[] cells = cells(item, 2, length);
            if (cells == null) {
                return previous;
            }
            if (length[0] != 2) {
                problem(CaptureProblem.INVALID_VALUE, item.pointer());
                stored = false;
                return previous;
            }
            if (!numbers(cells, 2)) {
                stored = false;
                return previous;
            }
            boolean good = true;
            Long t = integer(cells[0].text());
            long time = -1;
            if (t == null) {
                problem(CaptureProblem.INVALID_VALUE, cells[0].pointer());
                good = false;
            } else {
                time = t;
                if (previous >= 0 && t < previous) {
                    problem(CaptureProblem.TIME_ORDER, cells[0].pointer());
                    good = false;
                }
            }
            Long s = integer(cells[1].text());
            if (s == null) {
                problem(CaptureProblem.INVALID_VALUE, cells[1].pointer());
                good = false;
            } else if (sceneCount >= 0 && s >= sceneCount) {
                problem(CaptureProblem.INVALID_REFERENCE, cells[1].pointer());
                good = false;
            }
            if (good && stored) {
                markers.add(time, (int) (long) s);
            } else {
                stored = false;
            }
            return t == null ? previous : time;
        }

        /** A frame row {@code [t, ft, ...metrics]} (2.6). */
        private long frameRow(Event item, long previous) {
            int width = 2 + metrics.size();
            int[] length = new int[1];
            // a metrics member that has a problem leaves the width unknown: only t and ft are judged then
            Event[] cells = cells(item, metricsOk ? width : 2, length);
            if (cells == null) {
                return previous;
            }
            if (metricsOk ? length[0] != width : length[0] < 2 || length[0] > 4) {
                problem(CaptureProblem.INVALID_VALUE, item.pointer());
                stored = false;
                return previous;
            }
            if (!numbers(cells, length[0])) {
                stored = false;
                return previous;
            }
            boolean good = true;
            Long t = integer(cells[0].text());
            long time = -1;
            if (t == null) {
                problem(CaptureProblem.INVALID_VALUE, cells[0].pointer());
                good = false;
            } else {
                time = t;
                if (previous >= 0 && t <= previous) {
                    problem(CaptureProblem.TIME_ORDER, cells[0].pointer());
                    good = false;
                }
            }
            Long ft = integer(cells[1].text());
            if (ft == null || ft < 1 || ft > MAX_FRAME_TIME_US) {
                problem(CaptureProblem.INVALID_VALUE, cells[1].pointer());
                good = false;
            }
            int draws = 0;
            long bytesHeld = 0;
            if (metricsOk) {
                for (int m = 0; m < metrics.size(); m++) {
                    Event cell = cells[2 + m];
                    boolean drawCalls = metrics.get(m) == Metric.DRAW_CALLS;
                    Long value = integer(cell.text());
                    if (value == null || value > (drawCalls ? MAX_DRAW_CALLS : MAX_MEMORY_BYTES)) {
                        problem(CaptureProblem.INVALID_VALUE, cell.pointer());
                        good = false;
                    } else if (drawCalls) {
                        draws = (int) (long) value;
                    } else {
                        bytesHeld = value;
                    }
                }
            }
            if (good && stored) {
                frames.add(time, (int) (long) ft, draws, bytesHeld);
            } else {
                stored = false;
            }
            return t == null ? previous : time;
        }
    }
}
