package io.shipcheck.backend.modules.audio_cues;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.audio_cues.AudioLog.AudioEvents;
import io.shipcheck.backend.modules.audio_cues.AudioLog.Cue;
import io.shipcheck.backend.modules.audio_cues.AudioLog.VisualEvents;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and validates an audio cue log (docs/audio-cues.md, 2): the bytes become an {@link AudioLog}, or a list of
 * problems and none of the document is used. It never builds a tree of untrusted size and never opens anything the
 * document names.
 *
 * <p>Steps, in the order of 2.9. First the whole document is read once for the token-level rules ({@link SafeJson}:
 * encoding, syntax, size, depth, string length, duplicate names, and the length of a number inside an {@code x-} member)
 * and {@code format} and {@code formatVersion} are looked at before anything else; the first problem of these ends the
 * read with one problem. Then the structure is validated in document order (the labels, the cues and the visuals; the
 * rows of {@code audioEvents} and {@code visualEvents} are only counted), then the rows (a row can only be checked once
 * the catalogue is known, whatever the order of the members). At most {@value #MAX_PROBLEMS} problems are kept, then a
 * {@code more_problems} marker.
 */
final class LogReader {

    static final String FILE_SUFFIX = ".audio-cues.json";
    static final String FORMAT = "shipcheck.audio-cues";

    /** The largest log (8 MiB, the manifest's limit). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_CUES = 64;
    static final int MAX_VISUALS = 64;
    static final int MAX_ALTERNATIVES = 16;
    static final int MAX_AUDIO_EVENTS = 100_000;
    static final int MAX_VISUAL_EVENTS = 150_000;

    static final int MAX_POINTER = 128;
    private static final int MAX_LABEL = 120;
    private static final int MAX_X_NUMBER = 1000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final int MAX_WINDOW_MS = 10_000;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);
    private static final Pattern ID = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
    private static final Pattern INTEGER = Pattern.compile("^(0|[1-9][0-9]*)$");

    /** One thing wrong with the log; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(LogProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid log, or at least one problem. */
    record Result(AudioLog log, List<Problem> problems) {

        boolean valid() {
            return log != null;
        }
    }

    private LogReader() {}

    /** Events (tokens) between two looks at the stop request (docs/audio-cues.md, 2.8). */
    static final int CHECK_EVERY_EVENTS = 8192;

    /** The stop request seen from inside a reading, which cannot throw a checked exception; {@link #read} unwraps it. */
    private static final class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Cancelled(InterruptedException cause) {
            super("the run was asked to stop", cause, false, false);
        }
    }

    /** @param bytes the content of the log, at most {@link #MAX_BYTES}; no stop request is looked at */
    static Result read(byte[] bytes) {
        try {
            return read(bytes, () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException("a reading that cannot be cancelled was interrupted", e);
        }
    }

    /**
     * @param bytes the content of the log, at most {@link #MAX_BYTES}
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
            case SYNTAX -> new Problem(LogProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(LogProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(LogProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(LogProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(LogProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(LogProblem.DUPLICATE_KEY, e.pointer(), 0);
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
            return new Problem(LogProblem.WRONG_TYPE, "", 0);
        }
        if (format == null) {
            return new Problem(LogProblem.MISSING_MEMBER, "/format", 0);
        }
        if (format.kind() != Kind.STRING) {
            return new Problem(LogProblem.WRONG_TYPE, "/format", 0);
        }
        if (!FORMAT.equals(format.text())) {
            return new Problem(LogProblem.INVALID_VALUE, "/format", 0);
        }
        if (version == null) {
            return new Problem(LogProblem.MISSING_MEMBER, "/formatVersion", 0);
        }
        if (version.kind() != Kind.NUMBER) {
            return new Problem(LogProblem.WRONG_TYPE, "/formatVersion", 0);
        }
        Long number = integer(version.text());
        if (number == null) {
            return new Problem(LogProblem.INVALID_VALUE, "/formatVersion", 0);
        }
        if (number != 1) {
            return new Problem(LogProblem.UNSUPPORTED_VERSION, "/formatVersion", 0);
        }
        return null;
    }

    /**
     * The value of a non-negative integer written as digits (docs/audio-cues.md, 2.1: no sign, fraction, exponent or
     * leading zero), no longer than 16 characters, at most 2^53 - 1; else null.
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

        void add(LogProblem problem, String pointer) {
            if (list.size() >= MAX_PROBLEMS) {
                more = true;
                throw new Stop();
            }
            list.add(new Problem(problem, pointer, 0));
        }
    }

    /** An alternative of a cue that waits for the visual ids to be known. */
    private record PendingAlternative(int cue, String id, String pointer) {}

    /** What reads one row of an array; returns the time that the next row is compared with. */
    private interface RowReader {
        long row(Event item, long previous);
    }

    /** What the structure reading keeps of a cue; the log is built only when nothing is wrong. */
    private static final class CueDraft {
        String id = "";
        Boolean gameplay;
        /** 1 directional, 0 not, -1 unknown (the member has a problem). */
        int directional;
        int windowMs;
        final List<Integer> alternatives = new ArrayList<>();
    }

    private static final class Validator {

        private final byte[] bytes;
        private final Problems main = new Problems();
        /** Where {@link #problem} writes: the main list, and the list of an array while its rows are read. */
        private Problems problems = main;
        private SafeJson.Reader reader;

        private String name;
        private String engine;
        private String build;
        private boolean cuesSeen;
        private boolean visualsSeen;
        private boolean audioSeen;
        private boolean visualEventsSeen;
        /** The number of cue items kept (at most 64), or -1 when {@code cues} is not an array. */
        private int cueCount = -1;
        private int visualCount = -1;
        private boolean visualsClean;
        private final List<CueDraft> cues = new ArrayList<>();
        private final Set<String> cueIds = new HashSet<>();
        private final List<String> visuals = new ArrayList<>();
        private final Set<String> visualIds = new HashSet<>();
        private final List<PendingAlternative> pending = new ArrayList<>();

        /** The rows of each array (-1: it is not an array). */
        private long audioRows = -1;
        private long visualRows = -1;
        private boolean stored = true;
        private final AudioEvents audio = new AudioEvents();
        private final VisualEvents visual = new VisualEvents();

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
            Problems audioProblems = new Problems();
            Problems visualProblems = new Problems();
            readRows(audioProblems, visualProblems);
            if (append(audioProblems)) {
                append(visualProblems);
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
                main.list.add(new Problem(LogProblem.MORE_PROBLEMS, "", 0));
            }
            if (!main.list.isEmpty()) {
                return new Result(null, List.copyOf(main.list));
            }
            List<Cue> declared = new ArrayList<>();
            for (CueDraft draft : cues) {
                int[] alternatives = new int[draft.alternatives.size()];
                for (int i = 0; i < alternatives.length; i++) {
                    alternatives[i] = draft.alternatives.get(i);
                }
                declared.add(new Cue(draft.id, draft.gameplay, draft.directional == 1, draft.windowMs, alternatives));
            }
            return new Result(
                    new AudioLog(name, engine, build, List.copyOf(declared), List.copyOf(visuals), audio, visual), List.of());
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

        private void problem(LogProblem problem, String pointer) {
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
                problem(LogProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String text = value.text();
            int length = text.codePointCount(0, text.length());
            if (hasControl(text) || length < 1 || length > MAX_LABEL) {
                problem(LogProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return text;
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
                    case "log" -> labels(value);
                    case "cues" -> {
                        cuesSeen = true;
                        cues(value);
                    }
                    case "visuals" -> {
                        visualsSeen = true;
                        visuals(value);
                    }
                    case "audioEvents" -> {
                        audioSeen = true;
                        audioRows = count(value);
                    }
                    case "visualEvents" -> {
                        visualEventsSeen = true;
                        visualRows = count(value);
                    }
                    default -> unknown(member, value);
                }
            }
            if (!cuesSeen) {
                problem(LogProblem.MISSING_MEMBER, "/cues");
            }
            if (!visualsSeen) {
                problem(LogProblem.MISSING_MEMBER, "/visuals");
            }
            if (!audioSeen) {
                problem(LogProblem.MISSING_MEMBER, "/audioEvents");
            }
            if (!visualEventsSeen) {
                problem(LogProblem.MISSING_MEMBER, "/visualEvents");
            }
            resolveAlternatives();
            if (audioRows > MAX_AUDIO_EVENTS) {
                problem(LogProblem.TOO_MANY_ITEMS, "/audioEvents");
            }
            if (visualRows > MAX_VISUAL_EVENTS) {
                problem(LogProblem.TOO_MANY_ITEMS, "/visualEvents");
            }
        }

        /** A member that is not part of the format: an {@code x-} member is skipped, any other is a problem. */
        private void unknown(Event member, Event value) {
            if (!member.text().startsWith("x-")) {
                problem(LogProblem.UNKNOWN_MEMBER, member.pointer());
            }
            skip(value);
        }

        /** The number of rows of an array that is only counted here; -1 (and a problem) when it is not an array. */
        private long count(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(LogProblem.WRONG_TYPE, value.pointer());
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

        private void labels(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(LogProblem.WRONG_TYPE, value.pointer());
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
                    case "build" -> build = label(content);
                    default -> unknown(member, content);
                }
            }
        }

        // ---- the catalogue (section 3) ----------------------------------------------------------------

        /** The cues (3.1): 1 to 64, each an object. */
        private void cues(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(LogProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            int index = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (index >= MAX_CUES) {
                    if (!overflow) {
                        problem(LogProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                cue(item, index++);
            }
            cueCount = index;
            if (index == 0) {
                problem(LogProblem.INVALID_VALUE, value.pointer());
            }
        }

        private void cue(Event item, int index) {
            CueDraft draft = new CueDraft();
            cues.add(draft);
            if (item.kind() != Kind.START_OBJECT) {
                problem(LogProblem.WRONG_TYPE, item.pointer());
                skip(item);
                draft.directional = -1;
                return;
            }
            boolean idSeen = false;
            boolean roleSeen = false;
            boolean alternativesSeen = false;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "id" -> {
                        idSeen = true;
                        cueId(draft, content);
                    }
                    case "role" -> {
                        roleSeen = true;
                        role(draft, content);
                    }
                    case "alternatives" -> {
                        alternativesSeen = true;
                        alternatives(draft, content, index);
                    }
                    case "directional" -> directional(draft, content);
                    case "windowMs" -> window(draft, content);
                    default -> unknown(member, content);
                }
            }
            if (!idSeen) {
                problem(LogProblem.MISSING_MEMBER, item.pointer() + "/id");
            }
            if (!roleSeen) {
                problem(LogProblem.MISSING_MEMBER, item.pointer() + "/role");
            }
            if (!alternativesSeen) {
                problem(LogProblem.MISSING_MEMBER, item.pointer() + "/alternatives");
            }
        }

        private void cueId(CueDraft draft, Event content) {
            if (content.kind() != Kind.STRING) {
                problem(LogProblem.WRONG_TYPE, content.pointer());
                skip(content);
            } else if (!ID.matcher(content.text()).matches()) {
                problem(LogProblem.INVALID_VALUE, content.pointer());
            } else {
                if (!cueIds.add(content.text())) {
                    problem(LogProblem.DUPLICATE_NAME, content.pointer());
                }
                draft.id = content.text();
            }
        }

        private void role(CueDraft draft, Event content) {
            if (content.kind() != Kind.STRING) {
                problem(LogProblem.WRONG_TYPE, content.pointer());
                skip(content);
            } else if (content.text().equals("gameplay")) {
                draft.gameplay = true;
            } else if (content.text().equals("flavor")) {
                draft.gameplay = false;
            } else {
                problem(LogProblem.INVALID_VALUE, content.pointer());
            }
        }

        private void directional(CueDraft draft, Event content) {
            if (content.kind() == Kind.TRUE) {
                draft.directional = 1;
            } else if (content.kind() == Kind.FALSE) {
                draft.directional = 0;
            } else {
                problem(LogProblem.WRONG_TYPE, content.pointer());
                skip(content);
                draft.directional = -1;
            }
        }

        private void window(CueDraft draft, Event content) {
            if (content.kind() != Kind.NUMBER) {
                problem(LogProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return;
            }
            Long number = integer(content.text());
            if (number == null || number < 1 || number > MAX_WINDOW_MS) {
                problem(LogProblem.INVALID_VALUE, content.pointer());
                return;
            }
            draft.windowMs = (int) (long) number;
        }

        /** The alternatives of a cue: at most 16 strings, none twice; each is resolved once the visuals are known. */
        private void alternatives(CueDraft draft, Event value, int cue) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(LogProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            Set<String> seen = new HashSet<>();
            int items = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (items >= MAX_ALTERNATIVES) {
                    if (!overflow) {
                        problem(LogProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                items++;
                if (item.kind() != Kind.STRING) {
                    problem(LogProblem.WRONG_TYPE, item.pointer());
                    skip(item);
                } else if (!seen.add(item.text())) {
                    problem(LogProblem.DUPLICATE_NAME, item.pointer());
                } else {
                    pending.add(new PendingAlternative(cue, item.text(), item.pointer()));
                }
            }
        }

        /** The visual ids (3.2): 0 to 64 strings that are ids, none twice. */
        private void visuals(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(LogProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            visualsClean = true;
            int index = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (index >= MAX_VISUALS) {
                    if (!overflow) {
                        problem(LogProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                        visualsClean = false;
                    }
                    skip(item);
                    continue;
                }
                index++;
                visualId(item);
            }
            visualCount = index;
        }

        private void visualId(Event item) {
            if (item.kind() != Kind.STRING) {
                problem(LogProblem.WRONG_TYPE, item.pointer());
                skip(item);
                visualsClean = false;
                visuals.add("");
                return;
            }
            if (!ID.matcher(item.text()).matches()) {
                problem(LogProblem.INVALID_VALUE, item.pointer());
                visualsClean = false;
                visuals.add("");
                return;
            }
            if (!visualIds.add(item.text())) {
                problem(LogProblem.DUPLICATE_NAME, item.pointer());
                visualsClean = false;
            }
            visuals.add(item.text());
        }

        /**
         * An alternative names a declared visual (3.1): a typo is {@code invalid_reference} so that it never silently
         * disables a cue. Without a clean list of visuals there is nothing to compare with.
         */
        private void resolveAlternatives() {
            if (!visualsClean) {
                return;
            }
            for (PendingAlternative waiting : pending) {
                int index = visuals.indexOf(waiting.id());
                if (index < 0) {
                    problem(LogProblem.INVALID_REFERENCE, waiting.pointer());
                } else {
                    cues.get(waiting.cue()).alternatives.add(index);
                }
            }
        }

        // ---- the rows ----------------------------------------------------------------------------

        private void readRows(Problems audioProblems, Problems visualProblems) {
            stored = main.list.isEmpty();
            long audioBudget = Math.min(Math.max(audioRows, 0), MAX_AUDIO_EVENTS);
            long visualBudget = Math.min(Math.max(visualRows, 0), MAX_VISUAL_EVENTS);
            if (stored) {
                audio.allocate((int) audioBudget);
                visual.allocate((int) visualBudget);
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
                    if (value.kind() == Kind.START_ARRAY && member.text().equals("audioEvents")) {
                        rows(audioProblems, audioBudget, this::audioRow);
                    } else if (value.kind() == Kind.START_ARRAY && member.text().equals("visualEvents")) {
                        rows(visualProblems, visualBudget, this::visualRow);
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
         * The cells of a row that is an array (up to {@code wanted} of them kept, in order, nested values skipped) and how
         * many it has; null, after a problem, when the row is not an array.
         */
        private Event[] cells(Event item, int wanted, int[] length) {
            if (item.kind() != Kind.START_ARRAY) {
                skip(item);
                problem(LogProblem.WRONG_TYPE, item.pointer());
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
                    problem(LogProblem.WRONG_TYPE, cells[i].pointer());
                    good = false;
                }
            }
            return good;
        }

        /** An audio event {@code [t, c, d]} (2.5). */
        private long audioRow(Event item, long previous) {
            int[] length = new int[1];
            Event[] cells = cells(item, 3, length);
            if (cells == null) {
                return previous;
            }
            if (length[0] != 3) {
                problem(LogProblem.INVALID_VALUE, item.pointer());
                stored = false;
                return previous;
            }
            if (!numbers(cells, 3)) {
                stored = false;
                return previous;
            }
            boolean good = true;
            Long t = integer(cells[0].text());
            long time = -1;
            if (t == null) {
                problem(LogProblem.INVALID_VALUE, cells[0].pointer());
                good = false;
            } else {
                time = t;
                if (previous >= 0 && t < previous) {
                    problem(LogProblem.TIME_ORDER, cells[0].pointer());
                    good = false;
                }
            }
            Long c = integer(cells[1].text());
            int directional = -1;
            if (c == null) {
                problem(LogProblem.INVALID_VALUE, cells[1].pointer());
                good = false;
            } else if (cueCount >= 0 && c >= cueCount) {
                problem(LogProblem.INVALID_REFERENCE, cells[1].pointer());
                good = false;
            } else if (cueCount >= 0) {
                directional = cues.get((int) (long) c).directional;
            }
            Long d = integer(cells[2].text());
            if (d == null || d > 8) {
                problem(LogProblem.INVALID_VALUE, cells[2].pointer());
                good = false;
            } else if ((directional == 1 && d == 0) || (directional == 0 && d != 0)) {
                // the direction and the catalogue agree (2.5): a directional cue has 1 to 8, any other 0
                problem(LogProblem.INVALID_VALUE, cells[2].pointer());
                good = false;
            }
            if (good && stored) {
                audio.add(time, (int) (long) c, (int) (long) d);
            } else {
                stored = false;
            }
            return t == null ? previous : time;
        }

        /** A visual event {@code [t, v, d]} (2.6). */
        private long visualRow(Event item, long previous) {
            int[] length = new int[1];
            Event[] cells = cells(item, 3, length);
            if (cells == null) {
                return previous;
            }
            if (length[0] != 3) {
                problem(LogProblem.INVALID_VALUE, item.pointer());
                stored = false;
                return previous;
            }
            if (!numbers(cells, 3)) {
                stored = false;
                return previous;
            }
            boolean good = true;
            Long t = integer(cells[0].text());
            long time = -1;
            if (t == null) {
                problem(LogProblem.INVALID_VALUE, cells[0].pointer());
                good = false;
            } else {
                time = t;
                if (previous >= 0 && t < previous) {
                    problem(LogProblem.TIME_ORDER, cells[0].pointer());
                    good = false;
                }
            }
            Long v = integer(cells[1].text());
            if (v == null) {
                problem(LogProblem.INVALID_VALUE, cells[1].pointer());
                good = false;
            } else if (visualCount >= 0 && v >= visualCount) {
                problem(LogProblem.INVALID_REFERENCE, cells[1].pointer());
                good = false;
            }
            Long d = integer(cells[2].text());
            if (d == null || d > 8) {
                problem(LogProblem.INVALID_VALUE, cells[2].pointer());
                good = false;
            }
            if (good && stored) {
                visual.add(time, (int) (long) v, (int) (long) d);
            } else {
                stored = false;
            }
            return t == null ? previous : time;
        }
    }
}
