package io.shipcheck.backend.modules.session_stability;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.session_stability.SessionLog.Resource;
import io.shipcheck.backend.modules.session_stability.SessionLog.Unit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Reads and validates a resource series file (docs/session-stability.md, 2): the bytes become a {@link SessionLog}, or a
 * list of problems and none of the document is used. It never builds a tree of untrusted size and never opens anything the
 * document names: every value is an integer, and a sample is held as two primitives.
 *
 * <p>Steps, in the order of 2.9. First the whole document is read once for the token-level rules ({@link SafeJson}:
 * encoding, syntax, size, depth, string length, duplicate names, and the length of a number inside an {@code x-} member)
 * and {@code format} and {@code formatVersion} are looked at before anything else; the first problem of these ends the read
 * with one problem. Then the content is validated in two readings: the structure first, in document order (the labels and
 * the warm-up, then the members of each resource except {@code samples}, whose rows are only counted so that the arrays can
 * be sized), then the samples, resource by resource. At most {@value #MAX_PROBLEMS} problems are kept, then a
 * {@code more_problems} marker and the read ends.
 */
final class SessionReader {

    static final String FILE_SUFFIX = ".session-stability.json";
    static final String FORMAT = "shipcheck.session-stability";

    /** The largest file (8 MiB, the manifest's limit). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_RESOURCES = 16;
    static final int MAX_RESOURCE_SAMPLES = 50_000;
    static final int MAX_FILE_SAMPLES = 200_000;
    static final int MAX_POINTER = 128;

    /** The warm-up of a file that declares none (2.3). */
    static final long DEFAULT_WARMUP_MS = 300_000;

    static final long MAX_WARMUP_MS = 3_600_000;
    static final long MAX_TIME = (1L << 40) - 1;
    static final long MAX_VALUE = (1L << 53) - 1;
    static final long MAX_GROWTH = 1L << 40;

    /** Tokens between two looks at the stop request (docs/session-stability.md, 4.9). */
    static final int CHECK_EVERY_EVENTS = 8192;

    private static final int MAX_LABEL = 120;
    private static final int MAX_ID = 40;
    private static final int MAX_X_NUMBER = 1000;
    private static final int MAX_NUMBER_CHARACTERS = 16;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);

    /** One thing wrong with the file; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(SessionProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid log, or at least one problem. */
    record Result(SessionLog log, List<Problem> problems) {

        boolean valid() {
            return log != null;
        }
    }

    private SessionReader() {}

    /** The stop request seen from inside a reading, which cannot throw a checked exception; {@link #read} unwraps it. */
    private static final class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Cancelled(InterruptedException cause) {
            super("the run was asked to stop", cause, false, false);
        }
    }

    /** @param bytes the content of the file, at most {@link #MAX_BYTES}; no stop request is looked at */
    static Result read(byte[] bytes) {
        try {
            return read(bytes, () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException("a reading that cannot be cancelled was interrupted", e);
        }
    }

    /**
     * @param bytes the content of the file, at most {@link #MAX_BYTES}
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
            case SYNTAX -> new Problem(SessionProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(SessionProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(SessionProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(SessionProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(SessionProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(SessionProblem.DUPLICATE_KEY, e.pointer(), 0);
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
            return new Problem(SessionProblem.WRONG_TYPE, "", 0);
        }
        if (format == null) {
            return new Problem(SessionProblem.MISSING_MEMBER, "/format", 0);
        }
        if (format.kind() != Kind.STRING) {
            return new Problem(SessionProblem.WRONG_TYPE, "/format", 0);
        }
        if (!FORMAT.equals(format.text())) {
            return new Problem(SessionProblem.INVALID_VALUE, "/format", 0);
        }
        if (version == null) {
            return new Problem(SessionProblem.MISSING_MEMBER, "/formatVersion", 0);
        }
        if (version.kind() != Kind.NUMBER) {
            return new Problem(SessionProblem.WRONG_TYPE, "/formatVersion", 0);
        }
        Long number = integer(version.text());
        if (number == null) {
            return new Problem(SessionProblem.INVALID_VALUE, "/formatVersion", 0);
        }
        if (number != 1) {
            return new Problem(SessionProblem.UNSUPPORTED_VERSION, "/formatVersion", 0);
        }
        return null;
    }

    /**
     * The value of an integer written as digits (docs/session-stability.md, 2.1): a non-negative integer without sign,
     * fraction, exponent or leading zero, at most 16 characters and at most 2^53 - 1; else null. (A plus sign is not JSON and
     * never reaches this method: it is a syntax error of the reader.) Scanned by hand: no regular expression runs over the
     * text of a file.
     */
    static Long integer(String text) {
        int length = text.length();
        if (length < 1 || length > MAX_NUMBER_CHARACTERS || (text.charAt(0) == '0' && length > 1)) {
            return null;
        }
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        long value = Long.parseLong(text);
        return value > MAX_VALUE ? null : value;
    }

    /** At most {@value #MAX_POINTER} code points, never half of a surrogate pair. */
    static String cut(String pointer) {
        if (pointer.codePointCount(0, pointer.length()) <= MAX_POINTER) {
            return pointer;
        }
        return pointer.substring(0, pointer.offsetByCodePoints(0, MAX_POINTER));
    }

    /**
     * A resource id (docs/session-stability.md, 2.4): 1 to 40 characters, the first {@code a-z}, the others {@code a-z},
     * {@code 0-9} and {@code _}. Scanned by hand.
     */
    static boolean isId(String text) {
        int length = text.length();
        if (length < 1 || length > MAX_ID) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            boolean letter = c >= 'a' && c <= 'z';
            if (!letter && (i == 0 || !((c >= '0' && c <= '9') || c == '_'))) {
                return false;
            }
        }
        return true;
    }

    // ---- the second and the third reading: the structure, then the samples --------------------------

    /** Ends the read once the twenty-first problem is known. */
    private static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stop() {
            super("enough problems", null, false, false);
        }
    }

    /** What the readings keep of a resource; the log is built only when nothing is wrong. */
    private static final class Draft {
        String id;
        SessionLog.Kind kind;
        Unit unit;
        Long maxGrowth;
        /** The rows of {@code samples} as the structure reading counted them; -1 when the member is not an array. */
        int rows = -1;
        /** False when the resource is not an object: it has no samples to read. */
        boolean object;
        long[] times = new long[0];
        long[] values = new long[0];
        int stored;
    }

    private static final class Validator {

        private final byte[] bytes;
        private final Cancellation cancellation;
        private final List<Problem> problems = new ArrayList<>();
        private SafeJson.Reader reader;
        private long pulled;
        private boolean more;
        /** False as soon as anything is wrong: no sample is stored for a file that is not used. */
        private boolean stored = true;

        private String name;
        private String engine;
        private String build;
        private long warmup = DEFAULT_WARMUP_MS;
        private boolean resourcesSeen;
        private final List<Draft> drafts = new ArrayList<>();
        private final Set<String> ids = new HashSet<>();

        private int fileRows;
        private boolean fileOverflow;

        Validator(byte[] bytes, Cancellation cancellation) {
            this.bytes = bytes;
            this.cancellation = cancellation;
        }

        Result run() {
            try {
                structure();
                samples();
            } catch (Stop stop) {
                more = true;
            }
            if (more) {
                problems.add(new Problem(SessionProblem.MORE_PROBLEMS, "", 0));
            }
            if (!problems.isEmpty()) {
                return new Result(null, List.copyOf(problems));
            }
            List<Resource> resources = new ArrayList<>();
            for (Draft draft : drafts) {
                resources.add(new Resource(
                        draft.id,
                        draft.kind,
                        draft.unit,
                        draft.maxGrowth,
                        Arrays.copyOf(draft.times, draft.stored),
                        Arrays.copyOf(draft.values, draft.stored)));
            }
            return new Result(new SessionLog(name, engine, build, warmup, List.copyOf(resources)), List.of());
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

        private void problem(SessionProblem problem, String pointer) {
            stored = false;
            if (problems.size() >= MAX_PROBLEMS) {
                throw new Stop();
            }
            problems.add(new Problem(problem, pointer, 0));
        }

        /** Skips the value that begins with {@code first} (already pulled). */
        private void skip(Event first) {
            if (first.kind() != Kind.START_OBJECT && first.kind() != Kind.START_ARRAY) {
                return;
            }
            int depth = 1;
            while (depth > 0) {
                switch (pull().kind()) {
                    case START_OBJECT, START_ARRAY -> depth++;
                    case END_OBJECT, END_ARRAY -> depth--;
                    default -> {}
                }
            }
        }

        private static boolean hasControl(String value) {
            for (int i = 0; i < value.length(); i++) {
                if (Character.getType(value.charAt(i)) == Character.CONTROL) {
                    return true;
                }
            }
            return false;
        }

        /** A string of 1 to 120 code points without a control character; null (and a problem) otherwise. */
        private String label(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(SessionProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String content = value.text();
            int length = content.codePointCount(0, content.length());
            if (hasControl(content) || length < 1 || length > MAX_LABEL) {
                problem(SessionProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return content;
        }

        /** A member that is not part of the format: an {@code x-} member is skipped, any other is a problem. */
        private void unknown(Event member, Event value) {
            if (!member.text().startsWith("x-")) {
                problem(SessionProblem.UNKNOWN_MEMBER, member.pointer());
            }
            skip(value);
        }

        /** An object where one is expected; false (and a problem) otherwise. */
        private boolean object(Event value) {
            if (value.kind() == Kind.START_OBJECT) {
                return true;
            }
            problem(SessionProblem.WRONG_TYPE, value.pointer());
            skip(value);
            return false;
        }

        /** The value of an integer member in {@code [min, max]}; -1 (and a problem) when it is not usable. */
        private long number(Event content, long min, long max) {
            if (content.kind() != Kind.NUMBER) {
                problem(SessionProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return -1;
            }
            Long value = integer(content.text());
            if (value == null || value < min || value > max) {
                problem(SessionProblem.INVALID_VALUE, content.pointer());
                return -1;
            }
            return value;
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
                    case "session" -> session(value);
                    case "resources" -> {
                        resourcesSeen = true;
                        resources(value);
                    }
                    default -> unknown(member, value);
                }
            }
            if (!resourcesSeen) {
                problem(SessionProblem.MISSING_MEMBER, "/resources");
            }
        }

        private void session(Event value) {
            if (!object(value)) {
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
                    case "build" -> build = label(content);
                    case "warmupMs" -> {
                        long declared = number(content, 0, MAX_WARMUP_MS);
                        warmup = declared < 0 ? DEFAULT_WARMUP_MS : declared;
                    }
                    default -> unknown(member, content);
                }
            }
        }

        /** The resources (2.5): 1 to 16, each an object. */
        private void resources(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(SessionProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (drafts.size() >= MAX_RESOURCES) {
                    if (!overflow) {
                        problem(SessionProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                resource(item);
            }
            if (drafts.isEmpty()) {
                problem(SessionProblem.INVALID_VALUE, value.pointer());
            }
        }

        private void resource(Event item) {
            Draft draft = new Draft();
            drafts.add(draft);
            if (!object(item)) {
                return;
            }
            draft.object = true;
            String where = item.pointer();
            boolean idSeen = false;
            boolean kindSeen = false;
            boolean unitSeen = false;
            boolean samplesSeen = false;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "id" -> {
                        idSeen = true;
                        draft.id = identifier(content);
                    }
                    case "kind" -> {
                        kindSeen = true;
                        draft.kind = enumerated(content, SessionLog.Kind::of);
                    }
                    case "unit" -> {
                        unitSeen = true;
                        draft.unit = enumerated(content, Unit::of);
                    }
                    case "samples" -> {
                        samplesSeen = true;
                        draft.rows = content.kind() == Kind.START_ARRAY ? countRows() : skippedNotArray(content);
                    }
                    case "maxGrowthPerMinute" -> {
                        long limit = number(content, 1, MAX_GROWTH);
                        draft.maxGrowth = limit < 0 ? null : limit;
                    }
                    default -> unknown(member, content);
                }
            }
            if (!idSeen) {
                problem(SessionProblem.MISSING_MEMBER, where + "/id");
            }
            if (!kindSeen) {
                problem(SessionProblem.MISSING_MEMBER, where + "/kind");
            }
            if (!unitSeen) {
                problem(SessionProblem.MISSING_MEMBER, where + "/unit");
            }
            if (!samplesSeen) {
                problem(SessionProblem.MISSING_MEMBER, where + "/samples");
            }
            if (draft.kind != null && draft.unit != null && !SessionLog.agree(draft.kind, draft.unit)) {
                problem(SessionProblem.INVALID_VALUE, where + "/unit");
            }
        }

        /** The rows of an array whose START_ARRAY has been pulled; each row is skipped. */
        private int countRows() {
            int rows = 0;
            while (true) {
                Event row = pull();
                if (row.kind() == Kind.END_ARRAY) {
                    return rows;
                }
                rows++;
                skip(row);
            }
        }

        /** A {@code samples} member that is not an array: the samples reading reports it; here it is only skipped. */
        private int skippedNotArray(Event content) {
            skip(content);
            return -1;
        }

        /** A resource id (2.4); null (and a problem) otherwise. */
        private String identifier(Event content) {
            if (content.kind() != Kind.STRING) {
                problem(SessionProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return null;
            }
            if (!isId(content.text())) {
                problem(SessionProblem.INVALID_VALUE, content.pointer());
                return null;
            }
            if (!ids.add(content.text())) {
                problem(SessionProblem.DUPLICATE_NAME, content.pointer());
            }
            return content.text();
        }

        /** A string that is one of the values of an enum; null (and a problem) otherwise. */
        private <T> T enumerated(Event content, Function<String, T> parse) {
            if (content.kind() != Kind.STRING) {
                problem(SessionProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return null;
            }
            T value = parse.apply(content.text());
            if (value == null) {
                problem(SessionProblem.INVALID_VALUE, content.pointer());
            }
            return value;
        }

        // ---- the samples -------------------------------------------------------------------------

        private void samples() {
            try (SafeJson.Reader opened = SafeJson.open(bytes, LIMITS)) {
                reader = opened;
                pull(); // START_OBJECT
                while (true) {
                    Event member = pull();
                    if (member.kind() == Kind.END_OBJECT) {
                        break;
                    }
                    Event value = pull();
                    if (value.kind() == Kind.START_ARRAY && member.text().equals("resources")) {
                        resourceList();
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

        /** The resources array, its START_ARRAY pulled: only the {@code samples} of the resources the structure kept. */
        private void resourceList() {
            int index = 0;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (index >= drafts.size() || !drafts.get(index).object) {
                    index++;
                    skip(item);
                    continue;
                }
                Draft draft = drafts.get(index++);
                while (true) {
                    Event member = pull();
                    if (member.kind() == Kind.END_OBJECT) {
                        break;
                    }
                    Event value = pull();
                    if (member.text().equals("samples")) {
                        rows(value, draft);
                    } else {
                        skip(value);
                    }
                }
            }
        }

        /** The rows of one resource; {@code value} is the member's value, already pulled. */
        private void rows(Event value, Draft draft) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(SessionProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            if (stored) {
                int capacity = Math.max(0, Math.min(Math.min(draft.rows, MAX_RESOURCE_SAMPLES), MAX_FILE_SAMPLES - fileRows));
                draft.times = new long[capacity];
                draft.values = new long[capacity];
            }
            long previous = -1;
            int seen = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (overflow || fileOverflow) {
                    skip(item);
                    continue;
                }
                if (seen >= MAX_RESOURCE_SAMPLES) {
                    overflow = true;
                    problem(SessionProblem.TOO_MANY_ITEMS, value.pointer());
                    skip(item);
                    continue;
                }
                if (fileRows >= MAX_FILE_SAMPLES) {
                    fileOverflow = true;
                    problem(SessionProblem.TOO_MANY_ITEMS, "/resources");
                    skip(item);
                    continue;
                }
                seen++;
                fileRows++;
                previous = row(item, previous, draft);
            }
        }

        /** A sample {@code [t, v]} (2.6); returns the time that the next row is compared with. */
        private long row(Event item, long previous, Draft draft) {
            if (item.kind() != Kind.START_ARRAY) {
                skip(item);
                problem(SessionProblem.WRONG_TYPE, item.pointer());
                return previous;
            }
            Event[] cells = new Event[2];
            int length = 0;
            while (true) {
                Event cell = pull();
                if (cell.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (length < 2) {
                    cells[length] = cell;
                }
                length++;
                skip(cell);
            }
            if (length != 2) {
                problem(SessionProblem.INVALID_VALUE, item.pointer());
                return previous;
            }
            boolean numbers = true;
            for (Event cell : cells) {
                if (cell.kind() != Kind.NUMBER) {
                    problem(SessionProblem.WRONG_TYPE, cell.pointer());
                    numbers = false;
                }
            }
            if (!numbers) {
                return previous;
            }
            boolean good = true;
            Long t = integer(cells[0].text());
            if (t == null || t > MAX_TIME) {
                problem(SessionProblem.INVALID_VALUE, cells[0].pointer());
                good = false;
                t = null;
            } else if (previous >= 0 && t <= previous) {
                problem(SessionProblem.TIME_ORDER, cells[0].pointer());
                good = false;
            }
            Long v = integer(cells[1].text());
            if (v == null) {
                problem(SessionProblem.INVALID_VALUE, cells[1].pointer());
                good = false;
            }
            if (good && stored) {
                draft.times[draft.stored] = t;
                draft.values[draft.stored] = v;
                draft.stored++;
            }
            return t == null ? previous : t;
        }
    }
}
