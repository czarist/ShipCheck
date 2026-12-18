package io.shipcheck.backend.modules.ui_contrast;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Element;
import io.shipcheck.backend.modules.ui_contrast.UiExport.Screen;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and validates a UI export (docs/ui-contrast.md, 2): the bytes become a {@link UiExport}, or a list of problems
 * and none of the document is used. It never builds a tree of untrusted size and never opens anything the document
 * names.
 *
 * <p>Steps, in the order of 2.9. First the whole document is read once for the token-level rules ({@link SafeJson}:
 * encoding, syntax, size, depth, string length, duplicate names, and the length of a number inside an {@code x-} member)
 * and {@code format} and {@code formatVersion} are looked at before anything else; the first problem of these ends the
 * read with one problem. Then the content is validated in one reading, in document order (there are no cross-references
 * in this format). At most {@value #MAX_PROBLEMS} problems are kept, then a {@code more_problems} marker.
 */
final class ExportReader {

    static final String FILE_SUFFIX = ".ui-contrast.json";
    static final String FORMAT = "shipcheck.ui-contrast";

    /** The largest export (8 MiB, the manifest's limit). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_SCREENS = 100;
    static final int MAX_ELEMENTS = 5000;
    static final int MAX_POINTER = 128;

    /** Tokens between two looks at the stop request (docs/ui-contrast.md, 2.8). */
    static final int CHECK_EVERY_EVENTS = 8192;

    private static final int MAX_LABEL = 120;
    private static final int MAX_ID = 64;
    private static final int MAX_X_NUMBER = 1000;
    private static final int MAX_SIZE = 1000;
    private static final int DEFAULT_WEIGHT = 400;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);
    private static final Pattern INTEGER = Pattern.compile("^(0|[1-9][0-9]*)$");

    /** One thing wrong with the export; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(ExportProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid export, or at least one problem. */
    record Result(UiExport export, List<Problem> problems) {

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
            case SYNTAX -> new Problem(ExportProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(ExportProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(ExportProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(ExportProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(ExportProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(ExportProblem.DUPLICATE_KEY, e.pointer(), 0);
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
            return new Problem(ExportProblem.WRONG_TYPE, "", 0);
        }
        if (format == null) {
            return new Problem(ExportProblem.MISSING_MEMBER, "/format", 0);
        }
        if (format.kind() != Kind.STRING) {
            return new Problem(ExportProblem.WRONG_TYPE, "/format", 0);
        }
        if (!FORMAT.equals(format.text())) {
            return new Problem(ExportProblem.INVALID_VALUE, "/format", 0);
        }
        if (version == null) {
            return new Problem(ExportProblem.MISSING_MEMBER, "/formatVersion", 0);
        }
        if (version.kind() != Kind.NUMBER) {
            return new Problem(ExportProblem.WRONG_TYPE, "/formatVersion", 0);
        }
        Long number = integer(version.text());
        if (number == null) {
            return new Problem(ExportProblem.INVALID_VALUE, "/formatVersion", 0);
        }
        if (number != 1) {
            return new Problem(ExportProblem.UNSUPPORTED_VERSION, "/formatVersion", 0);
        }
        return null;
    }

    /**
     * The value of a non-negative integer written as digits (docs/ui-contrast.md, 2.1: no sign, fraction, exponent or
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

    /**
     * An identifier (docs/ui-contrast.md, 2.4): 1 to 64 ASCII characters, the first a letter or digit, the others letters,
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

    /** The value of an ASCII hexadecimal digit, or -1. */
    private static int hex(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        if (c >= 'A' && c <= 'F') {
            return c - 'A' + 10;
        }
        return -1;
    }

    /**
     * A colour (docs/ui-contrast.md, 2.7): {@code #rrggbb} or {@code #rrggbbaa}, either case. Returns the alpha in bits 24
     * to 31 and the colour in bits 0 to 23 (alpha 255 for six digits); -1 for anything else.
     */
    static long colour(String text) {
        int length = text.length();
        if ((length != 7 && length != 9) || text.charAt(0) != '#') {
            return -1;
        }
        long value = 0;
        for (int i = 1; i < length; i++) {
            int digit = hex(text.charAt(i));
            if (digit < 0) {
                return -1;
            }
            value = (value << 4) | digit;
        }
        return length == 7 ? (255L << 24) | value : ((value & 0xFF) << 24) | (value >> 8);
    }

    // ---- the second reading: the content --------------------------------------------------------------

    /** Ends the read once the twenty-first problem is known. */
    private static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stop() {
            super("enough problems", null, false, false);
        }
    }

    private enum Declared {
        TEXT,
        COMPONENT,
        EXEMPT
    }

    private static final class Validator {

        private final byte[] bytes;
        private final Cancellation cancellation;
        private final List<Problem> problems = new ArrayList<>();
        private SafeJson.Reader reader;
        private long pulled;

        private String name;
        private String engine;
        private String build;
        private boolean screensSeen;
        private final Set<String> screenIds = new HashSet<>();
        private final List<Screen> screens = new ArrayList<>();
        private int totalElements;
        private boolean elementsOverflow;
        private int text;
        private int component;
        private int exempt;

        Validator(byte[] bytes, Cancellation cancellation) {
            this.bytes = bytes;
            this.cancellation = cancellation;
        }

        Result run() {
            try {
                structure();
            } catch (Stop stop) {
                problems.add(new Problem(ExportProblem.MORE_PROBLEMS, "", 0));
            }
            if (!problems.isEmpty()) {
                return new Result(null, List.copyOf(problems));
            }
            return new Result(new UiExport(name, engine, build, List.copyOf(screens), text, component, exempt), List.of());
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

        private void problem(ExportProblem problem, String pointer) {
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
                problem(ExportProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String content = value.text();
            int length = content.codePointCount(0, content.length());
            if (hasControl(content) || length < 1 || length > MAX_LABEL) {
                problem(ExportProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return content;
        }

        /** A member that is not part of the format: an {@code x-} member is skipped, any other is a problem. */
        private void unknown(Event member, Event value) {
            if (!member.text().startsWith("x-")) {
                problem(ExportProblem.UNKNOWN_MEMBER, member.pointer());
            }
            skip(value);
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
                    case "screens" -> {
                        screensSeen = true;
                        screens(value);
                    }
                    default -> unknown(member, value);
                }
            }
            if (!screensSeen) {
                problem(ExportProblem.MISSING_MEMBER, "/screens");
            }
        }

        private void labels(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(ExportProblem.WRONG_TYPE, value.pointer());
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

        /** The screens (2.5): 1 to 100, each an object. */
        private void screens(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(ExportProblem.WRONG_TYPE, value.pointer());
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
                if (index >= MAX_SCREENS) {
                    if (!overflow) {
                        problem(ExportProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                index++;
                screen(item);
            }
            if (index == 0) {
                problem(ExportProblem.INVALID_VALUE, value.pointer());
            }
        }

        private void screen(Event item) {
            if (item.kind() != Kind.START_OBJECT) {
                problem(ExportProblem.WRONG_TYPE, item.pointer());
                skip(item);
                return;
            }
            String id = null;
            boolean idSeen = false;
            boolean elementsSeen = false;
            List<Element> judged = new ArrayList<>();
            Set<String> elementIds = new HashSet<>();
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "id" -> {
                        idSeen = true;
                        id = identifier(content, screenIds);
                    }
                    case "elements" -> {
                        elementsSeen = true;
                        elements(content, judged, elementIds);
                    }
                    default -> unknown(member, content);
                }
            }
            if (!idSeen) {
                problem(ExportProblem.MISSING_MEMBER, item.pointer() + "/id");
            }
            if (!elementsSeen) {
                problem(ExportProblem.MISSING_MEMBER, item.pointer() + "/elements");
            }
            screens.add(new Screen(id == null ? "" : id, List.copyOf(judged)));
        }

        /** An identifier that is unique among {@code seen}; null (and a problem) otherwise. */
        private String identifier(Event content, Set<String> seen) {
            if (content.kind() != Kind.STRING) {
                problem(ExportProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return null;
            }
            if (!isId(content.text())) {
                problem(ExportProblem.INVALID_VALUE, content.pointer());
                return null;
            }
            if (!seen.add(content.text())) {
                problem(ExportProblem.DUPLICATE_NAME, content.pointer());
            }
            return content.text();
        }

        private void elements(Event value, List<Element> judged, Set<String> elementIds) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(ExportProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    return;
                }
                if (totalElements >= MAX_ELEMENTS) {
                    if (!elementsOverflow) {
                        problem(ExportProblem.TOO_MANY_ITEMS, value.pointer());
                        elementsOverflow = true;
                    }
                    skip(item);
                    continue;
                }
                totalElements++;
                element(item, judged, elementIds);
            }
        }

        private void element(Event item, List<Element> judged, Set<String> elementIds) {
            if (item.kind() != Kind.START_OBJECT) {
                problem(ExportProblem.WRONG_TYPE, item.pointer());
                skip(item);
                return;
            }
            String id = null;
            boolean idSeen = false;
            boolean kindSeen = false;
            Declared kind = null;
            boolean fgSeen = false;
            boolean bgSeen = false;
            boolean sizeSeen = false;
            boolean weightSeen = false;
            boolean sizeBad = false;
            boolean weightBad = false;
            long fg = -1;
            long bg = -1;
            int size = 0;
            int weight = DEFAULT_WEIGHT;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "id" -> {
                        idSeen = true;
                        id = identifier(content, elementIds);
                    }
                    case "kind" -> {
                        kindSeen = true;
                        kind = kind(content);
                    }
                    case "fg" -> {
                        fgSeen = true;
                        fg = colourMember(content, false);
                    }
                    case "bg" -> {
                        bgSeen = true;
                        bg = colourMember(content, true);
                    }
                    case "sizePx" -> {
                        sizeSeen = true;
                        size = bounded(content);
                        sizeBad = size < 0;
                    }
                    case "weight" -> {
                        weightSeen = true;
                        int parsed = bounded(content);
                        weightBad = parsed < 0;
                        weight = weightBad ? DEFAULT_WEIGHT : parsed;
                    }
                    default -> unknown(member, content);
                }
            }
            String where = item.pointer();
            if (!idSeen) {
                problem(ExportProblem.MISSING_MEMBER, where + "/id");
            }
            if (!kindSeen) {
                problem(ExportProblem.MISSING_MEMBER, where + "/kind");
            }
            if (kind == null) {
                return; // no valid kind: no member can be required or refused
            }
            switch (kind) {
                case TEXT -> text++;
                case COMPONENT -> component++;
                case EXEMPT -> exempt++;
            }
            if (kind == Declared.EXEMPT) {
                return;
            }
            if (!fgSeen) {
                problem(ExportProblem.MISSING_MEMBER, where + "/fg");
            }
            if (!bgSeen) {
                problem(ExportProblem.MISSING_MEMBER, where + "/bg");
            }
            boolean isText = kind == Declared.TEXT;
            if (isText && !sizeSeen) {
                problem(ExportProblem.MISSING_MEMBER, where + "/sizePx");
            }
            if (!isText) {
                if (sizeSeen && !sizeBad) {
                    problem(ExportProblem.INVALID_VALUE, where + "/sizePx");
                }
                if (weightSeen && !weightBad) {
                    problem(ExportProblem.INVALID_VALUE, where + "/weight");
                }
            }
            if (id != null && fg >= 0 && bg >= 0 && (!isText || (sizeSeen && !sizeBad))) {
                judged.add(new Element(
                        id,
                        isText ? UiExport.Kind.TEXT : UiExport.Kind.COMPONENT,
                        (int) (fg & 0xFFFFFF),
                        (int) (fg >> 24),
                        (int) (bg & 0xFFFFFF),
                        isText ? size : 0,
                        isText ? weight : 0));
            }
        }

        private Declared kind(Event content) {
            if (content.kind() != Kind.STRING) {
                problem(ExportProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return null;
            }
            return switch (content.text()) {
                case "text" -> Declared.TEXT;
                case "component" -> Declared.COMPONENT;
                case "exempt" -> Declared.EXEMPT;
                default -> {
                    problem(ExportProblem.INVALID_VALUE, content.pointer());
                    yield null;
                }
            };
        }

        /** A colour (alpha in bits 24 to 31); -1 and a problem when it is not one, or when a background is translucent. */
        private long colourMember(Event content, boolean opaque) {
            if (content.kind() != Kind.STRING) {
                problem(ExportProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return -1;
            }
            long colour = colour(content.text());
            if (colour < 0 || (opaque && (colour >> 24) != 255)) {
                problem(ExportProblem.INVALID_VALUE, content.pointer());
                return -1;
            }
            return colour;
        }

        /** An integer from 1 to 1000; -1 (and a problem) otherwise. */
        private int bounded(Event content) {
            if (content.kind() != Kind.NUMBER) {
                problem(ExportProblem.WRONG_TYPE, content.pointer());
                skip(content);
                return -1;
            }
            Long number = integer(content.text());
            if (number == null || number < 1 || number > MAX_SIZE) {
                problem(ExportProblem.INVALID_VALUE, content.pointer());
                return -1;
            }
            return (int) (long) number;
        }
    }
}
