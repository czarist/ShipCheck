package io.shipcheck.backend.modules.layout_stress;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Element;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Layout;
import io.shipcheck.backend.modules.layout_stress.LayoutExport.Rect;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and validates a layout export (docs/layout-stress.md, 2): the bytes become a {@link LayoutExport}, or a list of
 * problems and none of the document is used. It never builds a tree of untrusted size, never opens anything the document
 * names and never lays anything out: every box is an integer already resolved by the producer.
 *
 * <p>Steps, in the order of 2.8. First the whole document is read once for the token-level rules ({@link SafeJson}:
 * encoding, syntax, size, depth, string length, duplicate names, and the length of a number inside an {@code x-} member)
 * and {@code format} and {@code formatVersion} are looked at before anything else; the first problem of these ends the
 * read with one problem. Then the content is validated in one reading, in document order; a {@code parent} is resolved
 * against the ids already read, because a parent is always an earlier element. At most {@value #MAX_PROBLEMS} problems are
 * kept, then a {@code more_problems} marker.
 */
final class ExportReader {

    static final String FILE_SUFFIX = ".layout-stress.json";
    static final String FORMAT = "shipcheck.layout-stress";

    /** The largest export (8 MiB, the manifest's limit). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_LAYOUTS = 120;
    static final int MAX_ELEMENTS_PER_LAYOUT = 1000;
    static final int MAX_ELEMENTS = 10000;
    static final int MAX_INTERACTIVE_PER_LAYOUT = 256;
    static final int MAX_ANCESTORS = 16;
    static final int MAX_POINTER = 128;

    /** Tokens between two looks at the stop request (docs/layout-stress.md, 2.7). */
    static final int CHECK_EVERY_EVENTS = 8192;

    private static final int MAX_LABEL = 120;
    private static final int MAX_ID = 64;
    private static final int MAX_X_NUMBER = 1000;
    private static final long MAX_VIEWPORT = 32768;
    private static final long MAX_COORDINATE = 1_000_000;
    private static final long MAX_SIZE = 1_000_000;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);
    private static final Pattern UNSIGNED = Pattern.compile("^(0|[1-9][0-9]*)$");
    private static final Pattern SIGNED = Pattern.compile("^(0|-?[1-9][0-9]*)$");

    /** One thing wrong with the export; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(LayoutProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid export, or at least one problem. */
    record Result(LayoutExport export, List<Problem> problems) {

        boolean valid() {
            return export != null;
        }
    }

    private ExportReader() {}

    /** The stop request seen from inside a reading, which cannot throw a checked exception; {@link #read} unwraps it. */
    private static final class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Cancelled(InterruptedException cause) {
            super("the run was asked to stop", cause, false, false);
        }
    }

    /** @param bytes the content of the export, at most {@link #MAX_BYTES}; no stop request is looked at */
    static Result read(byte[] bytes) {
        try {
            return read(bytes, () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException("a reading that cannot be cancelled was interrupted", e);
        }
    }

    /**
     * @param bytes the content of the export, at most {@link #MAX_BYTES}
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
            case SYNTAX -> new Problem(LayoutProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(LayoutProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(LayoutProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(LayoutProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(LayoutProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(LayoutProblem.DUPLICATE_KEY, e.pointer(), 0);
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
            return new Problem(LayoutProblem.WRONG_TYPE, "", 0);
        }
        if (format == null) {
            return new Problem(LayoutProblem.MISSING_MEMBER, "/format", 0);
        }
        if (format.kind() != Kind.STRING) {
            return new Problem(LayoutProblem.WRONG_TYPE, "/format", 0);
        }
        if (!FORMAT.equals(format.text())) {
            return new Problem(LayoutProblem.INVALID_VALUE, "/format", 0);
        }
        if (version == null) {
            return new Problem(LayoutProblem.MISSING_MEMBER, "/formatVersion", 0);
        }
        if (version.kind() != Kind.NUMBER) {
            return new Problem(LayoutProblem.WRONG_TYPE, "/formatVersion", 0);
        }
        Long number = integer(version.text(), false);
        if (number == null) {
            return new Problem(LayoutProblem.INVALID_VALUE, "/formatVersion", 0);
        }
        if (number != 1) {
            return new Problem(LayoutProblem.UNSUPPORTED_VERSION, "/formatVersion", 0);
        }
        return null;
    }

    /**
     * The value of an integer written as digits (docs/layout-stress.md, 2.1): no fraction, exponent, plus sign, leading
     * zero or {@code -0}, a leading minus only when {@code signed}, at most 16 characters; else null. (A plus sign is not
     * JSON and never reaches this method: it is a syntax error of the reader.)
     */
    static Long integer(String text, boolean signed) {
        if (text.length() > 16 || !(signed ? SIGNED : UNSIGNED).matcher(text).matches()) {
            return null;
        }
        return Long.parseLong(text);
    }

    /** At most {@value #MAX_POINTER} code points, never half of a surrogate pair. */
    static String cut(String pointer) {
        if (pointer.codePointCount(0, pointer.length()) <= MAX_POINTER) {
            return pointer;
        }
        return pointer.substring(0, pointer.offsetByCodePoints(0, MAX_POINTER));
    }

    /**
     * An identifier (docs/layout-stress.md, 2.4): 1 to 64 ASCII characters, the first a letter or digit, the others letters,
     * digits and {@code _ . / : -}. Scanned by hand: no regular expression runs over the text of a file.
     */
    static boolean isId(String text) {
        int length = text.length();
        if (length < 1 || length > MAX_ID) {
            return false;
        }
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (!isAlphanumeric(c) && (i == 0 || "_./:-".indexOf(c) < 0)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAlphanumeric(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    // ---- the second reading: the content --------------------------------------------------------------

    /** Ends the read once the twenty-first problem is known. */
    private static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stop() {
            super("enough problems", null, false, false);
        }
    }

    /** What a rectangle member reads: the four values and whether each one is a usable integer. */
    private static final class Fields {
        final long[] values = new long[4];
        final boolean[] ok = new boolean[4];

        boolean all() {
            return ok[0] && ok[1] && ok[2] && ok[3];
        }
    }

    private static final String[] RECT_NAMES = {"x", "y", "w", "h"};

    private static final class Validator {

        private final byte[] bytes;
        private final Cancellation cancellation;
        private final List<Problem> problems = new ArrayList<>();
        private SafeJson.Reader reader;
        private long pulled;
        /** How many problems were raised, also those past the cap (a monotonic count: an element is usable if it did not move it). */
        private int raised;

        private String name;
        private String engine;
        private String build;
        private boolean layoutsSeen;
        private final Set<String> layoutKeys = new HashSet<>();
        private final List<Layout> layouts = new ArrayList<>();
        private int totalElements;
        private boolean totalOverflow;

        // the layout being read
        private final List<Element> elements = new ArrayList<>();
        private final Map<String, Integer> ids = new HashMap<>();
        private int itemsInLayout;
        private int interactiveInLayout;
        private boolean layoutOverflow;
        private boolean interactiveOverflow;

        Validator(byte[] bytes, Cancellation cancellation) {
            this.bytes = bytes;
            this.cancellation = cancellation;
        }

        Result run() {
            try {
                structure();
            } catch (Stop stop) {
                problems.add(new Problem(LayoutProblem.MORE_PROBLEMS, "", 0));
            }
            if (!problems.isEmpty()) {
                return new Result(null, List.copyOf(problems));
            }
            return new Result(new LayoutExport(name, engine, build, List.copyOf(layouts)), List.of());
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

        private void problem(LayoutProblem problem, String pointer) {
            raised++;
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
                problem(LayoutProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String content = value.text();
            int length = content.codePointCount(0, content.length());
            if (hasControl(content) || length < 1 || length > MAX_LABEL) {
                problem(LayoutProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return content;
        }

        /**
         * A member that is not part of the format: an {@code x-} member is skipped where the format allows one (the top-level
         * object, a layout and an element), any other is a problem.
         */
        private void unknown(Event member, Event value, boolean notes) {
            if (!(notes && member.text().startsWith("x-"))) {
                problem(LayoutProblem.UNKNOWN_MEMBER, member.pointer());
            }
            skip(value);
        }

        /** An object where one is expected; false (and a problem) otherwise. */
        private boolean object(Event value) {
            if (value.kind() == Kind.START_OBJECT) {
                return true;
            }
            problem(LayoutProblem.WRONG_TYPE, value.pointer());
            skip(value);
            return false;
        }

        // ---- the structure -----------------------------------------------------------------------

        private void structure() {
            try (SafeJson.Reader opened = SafeJson.open(bytes, LIMITS)) {
                reader = opened;
                top();
            } catch (JsonException e) {
                throw new IllegalStateException("the document changed between two readings of it");
            } finally {
                reader = null; // a closed reader must not keep the decoded text alive after the reading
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
                    case "export" -> labels(value);
                    case "layouts" -> {
                        layoutsSeen = true;
                        layouts(value);
                    }
                    default -> unknown(member, value, true);
                }
            }
            if (!layoutsSeen) {
                problem(LayoutProblem.MISSING_MEMBER, "/layouts");
            }
        }

        private void labels(Event value) {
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
                    default -> unknown(member, content, false);
                }
            }
        }

        /** The layouts (2.5): 1 to 120, each an object. */
        private void layouts(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(LayoutProblem.WRONG_TYPE, value.pointer());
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
                if (index >= MAX_LAYOUTS) {
                    if (!overflow) {
                        problem(LayoutProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                index++;
                layout(item);
            }
            if (index == 0) {
                problem(LayoutProblem.INVALID_VALUE, value.pointer());
            }
        }

        private void layout(Event item) {
            if (!object(item)) {
                return;
            }
            String where = item.pointer();
            elements.clear();
            ids.clear();
            itemsInLayout = 0;
            interactiveInLayout = 0;
            layoutOverflow = false;
            interactiveOverflow = false;
            String screen = null;
            boolean screenSeen = false;
            boolean viewportSeen = false;
            boolean elementsSeen = false;
            long width = -1;
            long height = -1;
            Fields safe = null;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "screen" -> {
                        screenSeen = true;
                        screen = identifier(content);
                    }
                    case "viewport" -> {
                        viewportSeen = true;
                        long[] size = viewport(content);
                        width = size[0];
                        height = size[1];
                    }
                    case "safeArea" -> safe = safeArea(content);
                    case "elements" -> {
                        elementsSeen = true;
                        elements(content);
                    }
                    default -> unknown(member, content, true);
                }
            }
            if (!screenSeen) {
                problem(LayoutProblem.MISSING_MEMBER, where + "/screen");
            }
            if (!viewportSeen) {
                problem(LayoutProblem.MISSING_MEMBER, where + "/viewport");
            }
            if (!elementsSeen) {
                problem(LayoutProblem.MISSING_MEMBER, where + "/elements");
            }
            Rect safeArea = safe == null ? null : checkedSafeArea(safe, width, height, where + "/safeArea");
            if (screen != null && width > 0 && height > 0 && !layoutKeys.add(screen + "\n" + width + "x" + height)) {
                problem(LayoutProblem.DUPLICATE_NAME, where + "/screen");
            }
            layouts.add(new Layout(
                    screen == null ? "" : screen, (int) Math.max(width, 0), (int) Math.max(height, 0), safeArea, List.copyOf(elements)));
        }

        /** An identifier (2.4); null (and a problem) otherwise. Uniqueness is the caller's. */
        private String identifier(Event content) {
            if (content.kind() != Kind.STRING) {
                problem(LayoutProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return null;
            }
            if (!isId(content.text())) {
                problem(LayoutProblem.INVALID_VALUE, content.pointer());
                return null;
            }
            return content.text();
        }

        /**
         * The value of an integer member in {@code [min, max]}; {@link Long#MIN_VALUE} (and a problem) when it is not a
         * number, is not an integer of the grammar, or is outside the range.
         */
        private long number(Event content, long min, long max) {
            if (content.kind() != Kind.NUMBER) {
                problem(LayoutProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return Long.MIN_VALUE;
            }
            Long value = integer(content.text(), min < 0);
            if (value == null || value < min || value > max) {
                problem(LayoutProblem.INVALID_VALUE, content.pointer());
                return Long.MIN_VALUE;
            }
            return value;
        }

        /** A boolean literal: 1 for {@code true}, 0 for {@code false}, -1 (and a problem) for anything else. */
        private int bool(Event content) {
            if (content.kind() == Kind.TRUE) {
                return 1;
            }
            if (content.kind() == Kind.FALSE) {
                return 0;
            }
            problem(LayoutProblem.WRONG_TYPE, content.pointer());
            skip(content);
            return -1;
        }

        /** The viewport (2.5): {@code {width, height}}, each 1 to 32768; -1 for a member that is not usable. */
        private long[] viewport(Event value) {
            long[] size = {-1, -1};
            if (!object(value)) {
                return size;
            }
            boolean widthSeen = false;
            boolean heightSeen = false;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "width" -> {
                        widthSeen = true;
                        long width = number(content, 1, MAX_VIEWPORT);
                        size[0] = width == Long.MIN_VALUE ? -1 : width;
                    }
                    case "height" -> {
                        heightSeen = true;
                        long height = number(content, 1, MAX_VIEWPORT);
                        size[1] = height == Long.MIN_VALUE ? -1 : height;
                    }
                    default -> unknown(member, content, false);
                }
            }
            if (!widthSeen) {
                problem(LayoutProblem.MISSING_MEMBER, value.pointer() + "/width");
            }
            if (!heightSeen) {
                problem(LayoutProblem.MISSING_MEMBER, value.pointer() + "/height");
            }
            return size;
        }

        /**
         * A rectangle object ({@code x}, {@code y}, {@code w}, {@code h}), every member required; the four ranges are the
         * caller's. Null when the value is not an object.
         */
        private Fields rectangle(Event value, long[] min, long[] max) {
            if (!object(value)) {
                return null;
            }
            Fields fields = new Fields();
            boolean[] seen = new boolean[4];
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                int slot = switch (member.text()) {
                    case "x" -> 0;
                    case "y" -> 1;
                    case "w" -> 2;
                    case "h" -> 3;
                    default -> -1;
                };
                if (slot < 0) {
                    unknown(member, content, false);
                    continue;
                }
                seen[slot] = true;
                long number = number(content, min[slot], max[slot]);
                fields.values[slot] = number;
                fields.ok[slot] = number != Long.MIN_VALUE;
            }
            for (int i = 0; i < 4; i++) {
                if (!seen[i]) {
                    problem(LayoutProblem.MISSING_MEMBER, value.pointer() + "/" + RECT_NAMES[i]);
                }
            }
            return fields;
        }

        /** The members of a safe area, read before the viewport may be known; {@link #checkedSafeArea} judges them. */
        private Fields safeArea(Event value) {
            long low = -(1L << 53);
            long high = 1L << 53;
            return rectangle(value, new long[] {low, low, low, low}, new long[] {high, high, high, high});
        }

        /** The safe area is inside the viewport (2.5); the pointer is the member that breaks it. */
        private Rect checkedSafeArea(Fields safe, long width, long height, String where) {
            if (!safe.all()) {
                return null;
            }
            long x = safe.values[0];
            long y = safe.values[1];
            long w = safe.values[2];
            long h = safe.values[3];
            boolean bad = false;
            if (x < 0) {
                problem(LayoutProblem.INVALID_VALUE, where + "/x");
                bad = true;
            }
            if (y < 0) {
                problem(LayoutProblem.INVALID_VALUE, where + "/y");
                bad = true;
            }
            if (w < 1 || (width > 0 && x + w > width)) {
                problem(LayoutProblem.INVALID_VALUE, where + "/w");
                bad = true;
            }
            if (h < 1 || (height > 0 && y + h > height)) {
                problem(LayoutProblem.INVALID_VALUE, where + "/h");
                bad = true;
            }
            return bad ? null : new Rect((int) x, (int) y, (int) w, (int) h);
        }

        private void elements(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(LayoutProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (itemsInLayout >= MAX_ELEMENTS_PER_LAYOUT) {
                    if (!layoutOverflow) {
                        problem(LayoutProblem.TOO_MANY_ITEMS, value.pointer());
                        layoutOverflow = true;
                    }
                    skip(item);
                    continue;
                }
                if (totalElements >= MAX_ELEMENTS) {
                    if (!totalOverflow) {
                        problem(LayoutProblem.TOO_MANY_ITEMS, value.pointer());
                        totalOverflow = true;
                    }
                    skip(item);
                    continue;
                }
                totalElements++;
                itemsInLayout++;
                element(item, value.pointer());
            }
        }

        private LayoutExport.Kind kind(Event content) {
            if (content.kind() != Kind.STRING) {
                problem(LayoutProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return null;
            }
            for (LayoutExport.Kind candidate : LayoutExport.Kind.values()) {
                if (candidate.name().toLowerCase(Locale.ROOT).equals(content.text())) {
                    return candidate;
                }
            }
            problem(LayoutProblem.INVALID_VALUE, content.pointer());
            return null;
        }

        /** One element (2.6); it is kept only when nothing in it was wrong, so a later {@code parent} never meets half of one. */
        private void element(Event item, String arrayPointer) {
            if (!object(item)) {
                return;
            }
            int before = raised;
            String where = item.pointer();
            String id = null;
            boolean idSeen = false;
            boolean kindSeen = false;
            boolean interactiveSeen = false;
            LayoutExport.Kind kind = null;
            int interactive = -1;
            boolean[] seen = new boolean[4];
            long[] box = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
            long z = 0;
            int parent = -1;
            int ancestors = 0;
            boolean parentUnusable = false;
            boolean clipSeen = false;
            Fields clip = null;
            int scrolls = -1;
            int textOverflow = -1;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "id" -> {
                        idSeen = true;
                        id = identifier(content);
                        if (id != null && ids.containsKey(id)) {
                            problem(LayoutProblem.DUPLICATE_NAME, content.pointer());
                        }
                    }
                    case "kind" -> {
                        kindSeen = true;
                        kind = kind(content);
                    }
                    case "interactive" -> {
                        interactiveSeen = true;
                        interactive = bool(content);
                    }
                    case "x" -> {
                        seen[0] = true;
                        box[0] = number(content, -MAX_COORDINATE, MAX_COORDINATE);
                    }
                    case "y" -> {
                        seen[1] = true;
                        box[1] = number(content, -MAX_COORDINATE, MAX_COORDINATE);
                    }
                    case "w" -> {
                        seen[2] = true;
                        box[2] = number(content, 1, MAX_SIZE);
                    }
                    case "h" -> {
                        seen[3] = true;
                        box[3] = number(content, 1, MAX_SIZE);
                    }
                    case "z" -> {
                        long value = number(content, -MAX_COORDINATE, MAX_COORDINATE);
                        z = value == Long.MIN_VALUE ? 0 : value;
                    }
                    case "parent" -> {
                        if (content.kind() != Kind.STRING) {
                            problem(LayoutProblem.WRONG_TYPE, content.pointer());
                            skip(content);
                        } else {
                            Integer index = ids.get(content.text());
                            if (index == null) {
                                problem(LayoutProblem.INVALID_REFERENCE, content.pointer());
                            } else if (index < 0) {
                                parentUnusable = true; // an earlier element that was wrong: its own problem is reported
                            } else {
                                parent = index;
                                ancestors = elements.get(index).ancestors() + 1;
                                if (ancestors > MAX_ANCESTORS) {
                                    problem(LayoutProblem.TOO_DEEP, content.pointer());
                                }
                            }
                        }
                    }
                    case "clip" -> {
                        clipSeen = true;
                        clip = rectangle(
                                content,
                                new long[] {-MAX_COORDINATE, -MAX_COORDINATE, 0, 0},
                                new long[] {MAX_COORDINATE, MAX_COORDINATE, MAX_SIZE, MAX_SIZE});
                    }
                    case "scrolls" -> scrolls = bool(content);
                    case "textOverflow" -> textOverflow = bool(content);
                    default -> unknown(member, content, true);
                }
            }
            if (!idSeen) {
                problem(LayoutProblem.MISSING_MEMBER, where + "/id");
            }
            if (!kindSeen) {
                problem(LayoutProblem.MISSING_MEMBER, where + "/kind");
            }
            if (!interactiveSeen) {
                problem(LayoutProblem.MISSING_MEMBER, where + "/interactive");
            }
            for (int i = 0; i < 4; i++) {
                if (!seen[i]) {
                    problem(LayoutProblem.MISSING_MEMBER, where + "/" + RECT_NAMES[i]);
                }
            }
            if (kind == LayoutExport.Kind.DECOR && interactive == 1) {
                problem(LayoutProblem.INVALID_VALUE, where + "/interactive");
            }
            if (scrolls == 1 && !clipSeen) {
                problem(LayoutProblem.INVALID_VALUE, where + "/scrolls");
            }
            if (textOverflow == 1 && kind != null && kind != LayoutExport.Kind.TEXT) {
                problem(LayoutProblem.INVALID_VALUE, where + "/textOverflow");
            }
            if (interactive == 1 && ++interactiveInLayout > MAX_INTERACTIVE_PER_LAYOUT && !interactiveOverflow) {
                problem(LayoutProblem.TOO_MANY_ITEMS, arrayPointer);
                interactiveOverflow = true;
            }
            if (raised != before || id == null || parentUnusable) {
                if (id != null) {
                    ids.putIfAbsent(id, -1);
                }
                return;
            }
            Rect clipRect = clip == null
                    ? null
                    : new Rect((int) clip.values[0], (int) clip.values[1], (int) clip.values[2], (int) clip.values[3]);
            Rect inherited = null;
            boolean underScroll = false;
            if (parent >= 0) {
                Element above = elements.get(parent);
                inherited = above.inheritedClip();
                if (above.clip() != null) {
                    inherited = inherited == null ? above.clip() : inherited.intersect(above.clip());
                }
                underScroll = above.underScroll() || above.scrolls();
            }
            ids.put(id, elements.size());
            elements.add(new Element(
                    id,
                    kind,
                    interactive == 1,
                    new Rect((int) box[0], (int) box[1], (int) box[2], (int) box[3]),
                    (int) z,
                    parent,
                    ancestors,
                    clipRect,
                    scrolls == 1,
                    textOverflow == 1,
                    inherited,
                    underScroll));
        }
    }
}
