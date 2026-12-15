package io.shipcheck.backend.modules.build_integrity;

import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.build_integrity.Manifest.Build;
import io.shipcheck.backend.modules.build_integrity.Manifest.ExpectedFile;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Reads and validates a manifest (docs/manifest.md, 3): the bytes become a {@link Manifest}, or a list of problems
 * and none of the document is used. It never builds a tree of untrusted size and never opens anything a path names.
 *
 * <p>Three steps, in the order of docs/manifest.md 3.8. First the whole document is read once for the token-level
 * rules ({@link SafeJson}: encoding, syntax, size, depth, string length, duplicate names, and the length of a number
 * inside an {@code x-} member); the first one ends the read with one problem. Then {@code format} and
 * {@code formatVersion} are looked at before anything else; a problem there is one problem. Then the content is
 * validated in document order, collecting at most {@value #MAX_PROBLEMS} problems and a {@code more_problems} marker.
 */
final class ManifestReader {

    static final String FILE_NAME = "shipcheck.manifest.json";
    static final String FORMAT = "shipcheck.manifest";

    /** The largest manifest (8 MiB). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_FILES = 100_000;
    static final int MAX_REFERENCES_PER_FILE = 1000;
    static final int MAX_REFERENCES = 500_000;
    static final int MAX_GROUPS = 64;
    static final int MAX_IGNORE = 1000;
    static final int MAX_POINTER = 128;
    static final int MAX_PATH = 1024;
    private static final int MAX_X_NUMBER = 1000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);
    private static final Pattern GROUP = Pattern.compile("^[a-z][a-z0-9_]{0,39}$");
    private static final Pattern PLATFORM = Pattern.compile("^[a-z0-9][a-z0-9_.-]{0,39}$");
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern INTEGER = Pattern.compile("^(0|[1-9][0-9]*)$");

    /** One thing wrong with the manifest; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(ManifestProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid manifest, or at least one problem. */
    record Result(Manifest manifest, List<Problem> problems) {

        boolean valid() {
            return manifest != null;
        }
    }

    private ManifestReader() {}

    /**
     * @param bytes the content of the manifest, at most {@link #MAX_BYTES}
     * @param prefix the directory of the manifest within the input ({@code ""} or {@code Starfall-0.3.1/})
     */
    static Result read(byte[] bytes, String prefix) {
        Header header;
        try {
            header = scan(bytes);
        } catch (JsonException e) {
            return invalid(tokenProblem(e));
        }
        Problem first = header.problem();
        if (first != null) {
            return invalid(first);
        }
        return new Validator(bytes, prefix).run();
    }

    private static Result invalid(Problem problem) {
        return new Result(null, List.of(problem));
    }

    private static Problem tokenProblem(JsonException e) {
        return switch (e.problem()) {
            case SYNTAX -> new Problem(ManifestProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(ManifestProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(ManifestProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(ManifestProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(ManifestProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(ManifestProblem.DUPLICATE_KEY, e.pointer(), 0);
        };
    }

    // ---- the first reading: token level, then format and formatVersion -------------------------------

    private record Header(Problem problem) {}

    private static Header scan(byte[] bytes) throws JsonException {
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
                            // a number that the profile skips unread is still read for its length (token level)
                            throw new JsonException(SafeJson.Problem.TOO_LONG, 0, "");
                        }
                        xValueNext = false;
                    }
                }
                if (nameAtRoot) {
                    // the value of a member of the top-level object: the first event of it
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
            return new Header(new Problem(ManifestProblem.WRONG_TYPE, "", 0));
        }
        if (format == null) {
            return new Header(new Problem(ManifestProblem.MISSING_MEMBER, "/format", 0));
        }
        if (format.kind() != Kind.STRING) {
            return new Header(new Problem(ManifestProblem.WRONG_TYPE, "/format", 0));
        }
        if (!FORMAT.equals(format.text())) {
            return new Header(new Problem(ManifestProblem.INVALID_VALUE, "/format", 0));
        }
        if (version == null) {
            return new Header(new Problem(ManifestProblem.MISSING_MEMBER, "/formatVersion", 0));
        }
        if (version.kind() != Kind.NUMBER) {
            return new Header(new Problem(ManifestProblem.WRONG_TYPE, "/formatVersion", 0));
        }
        Long number = integer(version.text());
        if (number == null) {
            return new Header(new Problem(ManifestProblem.INVALID_VALUE, "/formatVersion", 0));
        }
        if (number != 1) {
            return new Header(new Problem(ManifestProblem.UNSUPPORTED_VERSION, "/formatVersion", 0));
        }
        return new Header(null);
    }

    /** The value of a non-negative integer written as digits, no longer than 16 characters, at most 2^53 - 1; else null. */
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

    // ---- the second reading: the content ---------------------------------------------------------------

    /** Ends the read once the twenty-first problem is known. */
    private static final class Stop extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stop() {
            super("enough problems", null, false, false);
        }
    }

    private static final class Validator {

        private final byte[] bytes;
        private final String prefix;
        private final int prefixLength;
        private final List<Problem> problems = new ArrayList<>();
        private final Set<String> paths = new HashSet<>();
        private final Set<String> groups = new TreeSet<>();
        private final List<ExpectedFile> files = new ArrayList<>();
        private List<String> ignore = List.of();
        private boolean report;
        private Build build = new Build(null, null, null);
        private boolean filesSeen;
        private boolean groupsOverflow;
        private long references;
        private boolean referencesOverflow;
        private SafeJson.Reader reader;

        Validator(byte[] bytes, String prefix) {
            this.bytes = bytes;
            this.prefix = prefix;
            this.prefixLength = prefix.codePointCount(0, prefix.length());
        }

        Result run() {
            try (SafeJson.Reader opened = SafeJson.open(bytes, LIMITS)) {
                reader = opened;
                top();
            } catch (Stop stop) {
                // the problems collected so far are the answer
            } catch (JsonException e) {
                throw new IllegalStateException("the document changed between two readings of it");
            }
            if (!problems.isEmpty()) {
                return new Result(null, List.copyOf(problems));
            }
            return new Result(
                    new Manifest(prefix, build, report, ignore, List.copyOf(files), Set.copyOf(groups)), List.of());
        }

        private Event pull() {
            try {
                Event event = reader.next();
                if (event == null) {
                    throw new IllegalStateException("the document ended early on the second reading");
                }
                return event;
            } catch (JsonException e) {
                throw new IllegalStateException("the document changed between two readings of it");
            }
        }

        private void problem(ManifestProblem problem, String pointer) {
            if (problems.size() >= MAX_PROBLEMS) {
                problems.add(new Problem(ManifestProblem.MORE_PROBLEMS, "", 0));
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
                Event event = pull();
                switch (event.kind()) {
                    case START_OBJECT, START_ARRAY -> depth++;
                    case END_OBJECT, END_ARRAY -> depth--;
                    default -> {}
                }
            }
        }

        private void top() {
            pull(); // START_OBJECT: the first reading checked it
            while (true) {
                Event name = pull();
                if (name.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event value = pull();
                String text = name.text();
                switch (text) {
                    case "format", "formatVersion" -> skip(value);
                    case "build" -> build(value);
                    case "unexpected" -> unexpected(value);
                    case "files" -> {
                        filesSeen = true;
                        files(value);
                    }
                    default -> {
                        if (!text.startsWith("x-")) {
                            problem(ManifestProblem.UNKNOWN_MEMBER, name.pointer());
                        }
                        skip(value);
                    }
                }
            }
            if (!filesSeen) {
                problem(ManifestProblem.MISSING_MEMBER, "/files");
            }
        }

        // ---- values ----------------------------------------------------------------------------

        /** A string of {@code min} to {@code max} code points that matches {@code pattern}; null (and a problem) otherwise. */
        private String string(Event value, int min, int max, Pattern pattern) {
            if (value.kind() != Kind.STRING) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String text = value.text();
            int length = text.codePointCount(0, text.length());
            if (hasControl(text) || length < min || length > max || (pattern != null && !pattern.matcher(text).matches())) {
                problem(ManifestProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return text;
        }

        private Boolean bool(Event value) {
            if (value.kind() == Kind.TRUE) {
                return Boolean.TRUE;
            }
            if (value.kind() == Kind.FALSE) {
                return Boolean.FALSE;
            }
            problem(ManifestProblem.WRONG_TYPE, value.pointer());
            skip(value);
            return null;
        }

        private Long size(Event value) {
            if (value.kind() != Kind.NUMBER) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            Long number = integer(value.text());
            if (number == null) {
                problem(ManifestProblem.INVALID_VALUE, value.pointer());
            }
            return number;
        }

        /** A normalized relative path (3.6); {@code prefix + path} also fits 1024 code points. Null (and a problem) otherwise. */
        private String path(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String text = value.text();
            if (!isPath(text)) {
                problem(ManifestProblem.INVALID_PATH, value.pointer());
                return null;
            }
            return text;
        }

        private boolean isPath(String text) {
            int length = text.codePointCount(0, text.length());
            if (length == 0 || length > MAX_PATH || prefixLength + length > MAX_PATH || text.indexOf('\\') >= 0 || hasControl(text)) {
                return false;
            }
            for (String segment : text.split("/", -1)) {
                if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                    return false;
                }
            }
            return true;
        }

        // ---- members ---------------------------------------------------------------------------

        private void build(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            String name = null;
            String version = null;
            String platform = null;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "name" -> name = string(content, 1, 120, null);
                    case "version" -> version = string(content, 1, 64, null);
                    case "platform" -> platform = string(content, 1, 40, PLATFORM);
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(ManifestProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(content);
                    }
                }
            }
            build = new Build(name, version, platform);
        }

        private void unexpected(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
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
                    case "report" -> {
                        Boolean flag = bool(content);
                        report = flag != null && flag;
                    }
                    case "ignore" -> ignore(content);
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(ManifestProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(content);
                    }
                }
            }
        }

        private void ignore(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            List<String> listed = new ArrayList<>();
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (overflow) {
                    skip(item);
                    continue;
                }
                if (listed.size() >= MAX_IGNORE) {
                    problem(ManifestProblem.TOO_MANY_ITEMS, value.pointer());
                    overflow = true;
                    skip(item);
                    continue;
                }
                String path = path(item);
                if (path != null) {
                    listed.add(path);
                }
            }
            ignore = List.copyOf(listed);
        }

        private void files(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            int count = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (overflow) {
                    skip(item);
                    continue;
                }
                if (++count > MAX_FILES) {
                    problem(ManifestProblem.TOO_MANY_ITEMS, value.pointer());
                    overflow = true;
                    skip(item);
                    continue;
                }
                file(item);
            }
        }

        private void file(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            String path = null;
            Long size = null;
            String sha256 = null;
            boolean required = true;
            boolean critical = false;
            String group = null;
            List<String> referenced = List.of();
            boolean pathSeen = false;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "path" -> {
                        pathSeen = true;
                        path = path(content);
                        if (path != null) {
                            if (path.equals(FILE_NAME)) {
                                problem(ManifestProblem.INVALID_VALUE, content.pointer());
                                path = null;
                            } else if (!paths.add(path)) {
                                problem(ManifestProblem.DUPLICATE_PATH, content.pointer());
                                path = null;
                            }
                        }
                    }
                    case "size" -> size = size(content);
                    case "sha256" -> sha256 = string(content, 64, 64, SHA256);
                    case "required" -> {
                        Boolean flag = bool(content);
                        required = flag == null || flag;
                    }
                    case "critical" -> {
                        Boolean flag = bool(content);
                        critical = flag != null && flag;
                    }
                    case "group" -> {
                        group = string(content, 1, 40, GROUP);
                        if (group != null) {
                            countGroup(group, content.pointer());
                        }
                    }
                    case "references" -> referenced = references(content);
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(ManifestProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(content);
                    }
                }
            }
            if (!pathSeen) {
                problem(ManifestProblem.MISSING_MEMBER, value.pointer() + "/path");
            }
            if (group == null) {
                countGroup("default", value.pointer() + "/group");
                group = "default";
            }
            if (path != null) {
                files.add(new ExpectedFile(path, size, sha256, required, critical, group, referenced));
            }
        }

        private void countGroup(String group, String pointer) {
            if (groups.add(group) && groups.size() > MAX_GROUPS && !groupsOverflow) {
                groupsOverflow = true;
                problem(ManifestProblem.TOO_MANY_ITEMS, pointer);
            }
        }

        private List<String> references(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(ManifestProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return List.of();
            }
            List<String> listed = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (overflow) {
                    skip(item);
                    continue;
                }
                if (listed.size() >= MAX_REFERENCES_PER_FILE) {
                    problem(ManifestProblem.TOO_MANY_ITEMS, value.pointer());
                    overflow = true;
                    skip(item);
                    continue;
                }
                if (references >= MAX_REFERENCES) {
                    if (!referencesOverflow) {
                        referencesOverflow = true;
                        problem(ManifestProblem.TOO_MANY_ITEMS, value.pointer());
                    }
                    overflow = true;
                    skip(item);
                    continue;
                }
                String path = path(item);
                if (path != null) {
                    if (!seen.add(path)) {
                        problem(ManifestProblem.DUPLICATE_PATH, item.pointer());
                    } else {
                        listed.add(path);
                        references++;
                    }
                }
            }
            return List.copyOf(listed);
        }
    }

    private static boolean hasControl(String text) {
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            if (Character.getType(codePoint) == Character.CONTROL) {
                return true;
            }
            i += Character.charCount(codePoint);
        }
        return false;
    }
}
