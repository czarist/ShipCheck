package io.shipcheck.backend.modules.input_sequence;

import io.shipcheck.backend.module.Cancellation;
import io.shipcheck.backend.module.parse.SafeJson;
import io.shipcheck.backend.module.parse.SafeJson.Event;
import io.shipcheck.backend.module.parse.SafeJson.JsonException;
import io.shipcheck.backend.module.parse.SafeJson.Kind;
import io.shipcheck.backend.module.parse.SafeJson.Limits;
import io.shipcheck.backend.modules.input_sequence.Recording.Control;
import io.shipcheck.backend.modules.input_sequence.Recording.ControlType;
import io.shipcheck.backend.modules.input_sequence.Recording.Device;
import io.shipcheck.backend.modules.input_sequence.Recording.DeviceKind;
import io.shipcheck.backend.modules.input_sequence.Recording.Rows;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads and validates a recording (docs/input-sequence.md, 3): the bytes become a {@link Recording}, or a list of problems
 * and none of the document is used. It never builds a tree of untrusted size and never opens anything the document names.
 *
 * <p>Steps, in the order of docs/input-sequence.md 3.8. First the whole document is read once for the token-level rules
 * ({@link SafeJson}: encoding, syntax, size, depth, string length, duplicate names, and the length of a number inside an
 * {@code x-} member) and {@code format} and {@code formatVersion} are looked at before anything else; the first problem of
 * these ends the read with one problem. Then the structure is validated in document order (the labels, the devices and
 * their controls; the rows are only counted), then the rows of {@code events} and of {@code applied} (a row can only be
 * checked once the devices are known, whatever the order of the members). At most {@value #MAX_PROBLEMS} problems are
 * kept, then a {@code more_problems} marker.
 */
final class RecordingReader {

    static final String FILE_SUFFIX = ".input-sequence.json";
    static final String FORMAT = "shipcheck.input-sequence";

    /** The largest recording (8 MiB, the manifest's limit). */
    static final int MAX_BYTES = 8 * 1024 * 1024;

    static final int MAX_PROBLEMS = 20;
    static final int MAX_DEVICES = 8;
    static final int MAX_CONTROLS = 64;
    /** The rows of {@code events} and {@code applied} together. */
    static final int MAX_ROWS = 500_000;

    static final int MAX_POINTER = 128;
    private static final int MAX_LABEL = 120;
    private static final int MAX_X_NUMBER = 1000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final int MILLIONTHS = 1_000_000;

    private static final Limits LIMITS = new Limits(MAX_BYTES, 6, 1024);
    private static final Pattern TOKEN = Pattern.compile("^[a-z][a-z0-9_]{0,31}$");
    private static final Pattern INTEGER = Pattern.compile("^(0|[1-9][0-9]*)$");
    private static final Pattern DECIMAL = Pattern.compile("^-?(0|[1-9][0-9]*)(\\.[0-9]{1,6})?$");

    /** One thing wrong with the recording; {@code line} is set for a syntax error only (0 otherwise). */
    record Problem(SequenceProblem problem, String pointer, int line) {

        Problem {
            pointer = cut(pointer);
        }
    }

    /** Exactly one of the two: a valid recording, or at least one problem. */
    record Result(Recording recording, List<Problem> problems) {

        boolean valid() {
            return recording != null;
        }
    }

    private RecordingReader() {}

    /**
     * Events (tokens) between two looks at the stop request. A row of {@code events} or {@code applied} is at least six
     * tokens, so this is under 10000 rows (docs/input-sequence.md 3.7 and 4.8).
     */
    static final int CHECK_EVERY_EVENTS = 8192;

    /** The stop request seen from inside a reading, which cannot throw a checked exception; {@link #read} unwraps it. */
    private static final class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Cancelled(InterruptedException cause) {
            super("the run was asked to stop", cause, false, false);
        }
    }

    /** @param bytes the content of the recording, at most {@link #MAX_BYTES}; no stop request is looked at */
    static Result read(byte[] bytes) {
        try {
            return read(bytes, () -> false);
        } catch (InterruptedException e) {
            throw new IllegalStateException("a reading that cannot be cancelled was interrupted", e);
        }
    }

    /**
     * @param bytes the content of the recording, at most {@link #MAX_BYTES}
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
            case SYNTAX -> new Problem(SequenceProblem.SYNTAX, "", e.line());
            case ENCODING -> new Problem(SequenceProblem.ENCODING, "", 0);
            case TOO_LARGE -> new Problem(SequenceProblem.TOO_LARGE, "", 0);
            case TOO_DEEP -> new Problem(SequenceProblem.TOO_DEEP, "", 0);
            case TOO_LONG -> new Problem(SequenceProblem.TOO_LONG, "", 0);
            case DUPLICATE_KEY -> new Problem(SequenceProblem.DUPLICATE_KEY, e.pointer(), 0);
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
            return new Problem(SequenceProblem.WRONG_TYPE, "", 0);
        }
        if (format == null) {
            return new Problem(SequenceProblem.MISSING_MEMBER, "/format", 0);
        }
        if (format.kind() != Kind.STRING) {
            return new Problem(SequenceProblem.WRONG_TYPE, "/format", 0);
        }
        if (!FORMAT.equals(format.text())) {
            return new Problem(SequenceProblem.INVALID_VALUE, "/format", 0);
        }
        if (version == null) {
            return new Problem(SequenceProblem.MISSING_MEMBER, "/formatVersion", 0);
        }
        if (version.kind() != Kind.NUMBER) {
            return new Problem(SequenceProblem.WRONG_TYPE, "/formatVersion", 0);
        }
        Long number = integer(version.text());
        if (number == null) {
            return new Problem(SequenceProblem.INVALID_VALUE, "/formatVersion", 0);
        }
        if (number != 1) {
            return new Problem(SequenceProblem.UNSUPPORTED_VERSION, "/formatVersion", 0);
        }
        return null;
    }

    /** The value of a non-negative integer written as digits, no longer than 16 characters, at most 2^53 - 1; else null. */
    static Long integer(String text) {
        if (text.length() > 16 || !INTEGER.matcher(text).matches()) {
            return null;
        }
        long value = Long.parseLong(text);
        return value > MAX_SAFE_INTEGER ? null : value;
    }

    /**
     * A decimal of the grammar of docs/input-sequence.md 3.1 (at most 16 characters, at most 6 digits after the point, no
     * exponent, no plus, no leading zero) in millionths, exactly, by shifting the text; null for anything else and for a
     * value whose magnitude is more than 1 (no kind of control has a larger one, so nothing can overflow).
     */
    static Integer decimal(String text) {
        if (text.length() > 16 || !DECIMAL.matcher(text).matches()) {
            return null;
        }
        boolean negative = text.charAt(0) == '-';
        int start = negative ? 1 : 0;
        int point = text.indexOf('.');
        String whole = point < 0 ? text.substring(start) : text.substring(start, point);
        if (whole.length() != 1) {
            return null;
        }
        int value = (whole.charAt(0) - '0') * MILLIONTHS;
        if (point >= 0) {
            String fraction = text.substring(point + 1);
            value += Integer.parseInt(fraction) * (int) Math.pow(10, 6 - fraction.length());
        }
        if (value > MILLIONTHS) {
            return null;
        }
        return negative ? -value : value;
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

    private static final class ControlDraft {
        String name;
        ControlType type;
        String stick;
        String stickPointer;
    }

    private static final class DeviceDraft {
        String id;
        DeviceKind kind;
        final List<ControlDraft> controls = new ArrayList<>();
    }

    /** The problems of one reading, at most {@value #MAX_PROBLEMS} and a flag for more. */
    private static final class Problems {
        final List<Problem> list = new ArrayList<>();
        boolean more;

        void add(SequenceProblem problem, String pointer) {
            if (list.size() >= MAX_PROBLEMS) {
                more = true;
                throw new Stop();
            }
            list.add(new Problem(problem, pointer, 0));
        }
    }

    private static final class Validator {

        private final byte[] bytes;
        private final Problems main = new Problems();
        /** Where {@link #problem} writes: the main list, and the list of an array while its rows are read. */
        private Problems problems = main;
        private SafeJson.Reader reader;

        private String name;
        private String profile;
        private boolean devicesKnown;
        private boolean devicesSeen;
        private boolean eventsSeen;
        private final List<DeviceDraft> devices = new ArrayList<>();
        private final Set<String> deviceIds = new HashSet<>();
        /** The rows of each array (-1: it is not an array) and what a row may refer to. */
        private long eventRows;
        private long appliedRows;
        private boolean stored = true;
        private final Rows events = new Rows();
        private final Rows applied = new Rows();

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
            Problems eventProblems = new Problems();
            Problems appliedProblems = new Problems();
            readRows(eventProblems, appliedProblems);
            if (append(eventProblems)) {
                append(appliedProblems);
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
                main.list.add(new Problem(SequenceProblem.MORE_PROBLEMS, "", 0));
            }
            if (!main.list.isEmpty()) {
                return new Result(null, List.copyOf(main.list));
            }
            List<Device> built = new ArrayList<>();
            for (DeviceDraft draft : devices) {
                List<Control> controls = new ArrayList<>();
                for (ControlDraft control : draft.controls) {
                    controls.add(new Control(control.name, control.type, control.stick));
                }
                built.add(new Device(draft.id, draft.kind, List.copyOf(controls)));
            }
            return new Result(new Recording(name, profile, List.copyOf(built), events, applied), List.of());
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

        private void problem(SequenceProblem problem, String pointer) {
            problems.add(problem, pointer);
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

        private static boolean hasControl(String text) {
            for (int i = 0; i < text.length(); i++) {
                if (Character.getType(text.charAt(i)) == Character.CONTROL) {
                    return true;
                }
            }
            return false;
        }

        /** A string of {@code min} to {@code max} code points; null (and a problem) otherwise. */
        private String label(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            String text = value.text();
            int length = text.codePointCount(0, text.length());
            if (hasControl(text) || length < 1 || length > MAX_LABEL) {
                problem(SequenceProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return text;
        }

        /** A token (an id, a name, a stick label); null (and a problem) otherwise. */
        private String token(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            if (!TOKEN.matcher(value.text()).matches()) {
                problem(SequenceProblem.INVALID_VALUE, value.pointer());
                return null;
            }
            return value.text();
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
                    case "recording" -> recording(value);
                    case "devices" -> {
                        devicesSeen = true;
                        devices(value);
                    }
                    case "events" -> {
                        eventsSeen = true;
                        eventRows = count(value);
                    }
                    case "applied" -> appliedRows = count(value);
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(SequenceProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(value);
                    }
                }
            }
            if (!devicesSeen) {
                problem(SequenceProblem.MISSING_MEMBER, "/devices");
            }
            if (!eventsSeen) {
                problem(SequenceProblem.MISSING_MEMBER, "/events");
            }
            // -1 is "not an array" (a wrong_type problem was reported): it must not offset the rows of the other array
            if (Math.max(eventRows, 0) + Math.max(appliedRows, 0) > MAX_ROWS) {
                problem(SequenceProblem.TOO_MANY_ITEMS, eventRows > MAX_ROWS ? "/events" : "/applied");
            }
        }

        /** The number of rows of an array that is only counted here; -1 (and a problem) when it is not an array. */
        private long count(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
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

        private void recording(Event value) {
            if (value.kind() != Kind.START_OBJECT) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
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
                    case "profile" -> profile = label(content);
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(SequenceProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(content);
                    }
                }
            }
        }

        private void devices(Event value) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            devicesKnown = true;
            int index = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (index >= MAX_DEVICES) {
                    if (!overflow) {
                        problem(SequenceProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                index++;
                device(item);
            }
            if (index == 0) {
                problem(SequenceProblem.INVALID_VALUE, value.pointer());
            }
        }

        private void device(Event item) {
            DeviceDraft draft = new DeviceDraft();
            devices.add(draft);
            if (item.kind() != Kind.START_OBJECT) {
                problem(SequenceProblem.WRONG_TYPE, item.pointer());
                skip(item);
                return;
            }
            boolean idSeen = false;
            boolean kindSeen = false;
            boolean controlsSeen = false;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "id" -> {
                        idSeen = true;
                        String id = token(content);
                        if (id != null && !deviceIds.add(id)) {
                            problem(SequenceProblem.DUPLICATE_NAME, content.pointer());
                        } else {
                            draft.id = id;
                        }
                    }
                    case "kind" -> {
                        kindSeen = true;
                        draft.kind = kind(content);
                    }
                    case "controls" -> {
                        controlsSeen = true;
                        controls(content, draft);
                    }
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(SequenceProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(content);
                    }
                }
            }
            if (!idSeen) {
                problem(SequenceProblem.MISSING_MEMBER, item.pointer() + "/id");
            }
            if (!kindSeen) {
                problem(SequenceProblem.MISSING_MEMBER, item.pointer() + "/kind");
            }
            if (!controlsSeen) {
                problem(SequenceProblem.MISSING_MEMBER, item.pointer() + "/controls");
            }
            sticksAndKinds(draft);
        }

        private DeviceKind kind(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            DeviceKind kind = DeviceKind.fromWire(value.text());
            if (kind == null) {
                problem(SequenceProblem.INVALID_VALUE, value.pointer());
            }
            return kind;
        }

        private void controls(Event value, DeviceDraft draft) {
            if (value.kind() != Kind.START_ARRAY) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return;
            }
            Set<String> names = new HashSet<>();
            int index = 0;
            boolean overflow = false;
            while (true) {
                Event item = pull();
                if (item.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (index >= MAX_CONTROLS) {
                    if (!overflow) {
                        problem(SequenceProblem.TOO_MANY_ITEMS, value.pointer());
                        overflow = true;
                    }
                    skip(item);
                    continue;
                }
                index++;
                control(item, draft, names);
            }
            if (index == 0) {
                problem(SequenceProblem.INVALID_VALUE, value.pointer());
            }
        }

        private void control(Event item, DeviceDraft draft, Set<String> names) {
            ControlDraft control = new ControlDraft();
            draft.controls.add(control);
            if (item.kind() != Kind.START_OBJECT) {
                problem(SequenceProblem.WRONG_TYPE, item.pointer());
                skip(item);
                return;
            }
            boolean nameSeen = false;
            boolean typeSeen = false;
            while (true) {
                Event member = pull();
                if (member.kind() == Kind.END_OBJECT) {
                    break;
                }
                Event content = pull();
                switch (member.text()) {
                    case "name" -> {
                        nameSeen = true;
                        String text = token(content);
                        if (text != null && !names.add(text)) {
                            problem(SequenceProblem.DUPLICATE_NAME, content.pointer());
                        } else {
                            control.name = text;
                        }
                    }
                    case "type" -> {
                        typeSeen = true;
                        control.type = type(content);
                    }
                    case "stick" -> {
                        control.stick = token(content);
                        control.stickPointer = content.pointer();
                    }
                    default -> {
                        if (!member.text().startsWith("x-")) {
                            problem(SequenceProblem.UNKNOWN_MEMBER, member.pointer());
                        }
                        skip(content);
                    }
                }
            }
            if (!nameSeen) {
                problem(SequenceProblem.MISSING_MEMBER, item.pointer() + "/name");
            }
            if (!typeSeen) {
                problem(SequenceProblem.MISSING_MEMBER, item.pointer() + "/type");
            }
        }

        private ControlType type(Event value) {
            if (value.kind() != Kind.STRING) {
                problem(SequenceProblem.WRONG_TYPE, value.pointer());
                skip(value);
                return null;
            }
            ControlType type = ControlType.fromWire(value.text());
            if (type == null) {
                problem(SequenceProblem.INVALID_VALUE, value.pointer());
            }
            return type;
        }

        /**
         * The rules that need the whole device: the types a kind of device may have, a stick only on an axis, and a stick
         * label that is used by exactly two controls (the lone control, or the third, is the problem).
         */
        private void sticksAndKinds(DeviceDraft draft) {
            Map<String, Integer> uses = new HashMap<>();
            for (int i = 0; i < draft.controls.size(); i++) {
                ControlDraft control = draft.controls.get(i);
                String base = "/devices/" + devices.indexOf(draft) + "/controls/" + i;
                if (control.type != null && draft.kind != null && !allowed(draft.kind, control.type)) {
                    problem(SequenceProblem.INVALID_VALUE, base + "/type");
                }
                if (control.stick == null) {
                    continue;
                }
                if (control.type != null && control.type != ControlType.AXIS) {
                    problem(SequenceProblem.INVALID_VALUE, control.stickPointer);
                    control.stick = null;
                    continue;
                }
                int used = uses.merge(control.stick, 1, Integer::sum);
                if (used > 2) {
                    problem(SequenceProblem.INVALID_VALUE, control.stickPointer);
                }
            }
            for (ControlDraft control : draft.controls) {
                if (control.stick != null && uses.get(control.stick) == 1) {
                    problem(SequenceProblem.INVALID_VALUE, control.stickPointer);
                }
            }
        }

        private static boolean allowed(DeviceKind kind, ControlType type) {
            return switch (kind) {
                case GAMEPAD -> true;
                case KEYBOARD -> type == ControlType.BUTTON;
                case MOUSE -> type != ControlType.TRIGGER;
            };
        }

        // ---- the rows ----------------------------------------------------------------------------

        private void readRows(Problems eventProblems, Problems appliedProblems) {
            stored = main.list.isEmpty();
            long eventBudget = Math.min(Math.max(eventRows, 0), MAX_ROWS);
            long appliedBudget = Math.min(Math.max(appliedRows, 0), MAX_ROWS - eventBudget);
            try (SafeJson.Reader opened = SafeJson.open(bytes, LIMITS)) {
                reader = opened;
                pull(); // START_OBJECT
                while (true) {
                    Event member = pull();
                    if (member.kind() == Kind.END_OBJECT) {
                        break;
                    }
                    Event value = pull();
                    if (value.kind() == Kind.START_ARRAY && member.text().equals("events")) {
                        rows(eventProblems, events, eventBudget);
                    } else if (value.kind() == Kind.START_ARRAY && member.text().equals("applied")) {
                        rows(appliedProblems, applied, appliedBudget);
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
        private void rows(Problems into, Rows sink, long budget) {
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
                    previous = row(item, sink, previous);
                } catch (Stop stop) {
                    // this array has more problems than are reported: the rest of it is not looked at
                    skipToEnd();
                    return;
                }
            }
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

        /** One row; returns the time of it for the order check of the next one (or the previous one when its time is wrong). */
        private long row(Event item, Rows sink, long previous) {
            if (item.kind() != Kind.START_ARRAY) {
                skip(item);
                problem(SequenceProblem.WRONG_TYPE, item.pointer());
                return previous;
            }
            Event[] cells = new Event[4];
            int length = 0;
            while (true) {
                Event cell = pull();
                if (cell.kind() == Kind.END_ARRAY) {
                    break;
                }
                if (length < 4) {
                    cells[length] = cell;
                }
                length++;
                skip(cell);
            }
            if (length != 4) {
                problem(SequenceProblem.INVALID_VALUE, item.pointer());
                return previous;
            }
            boolean good = true;
            for (Event cell : cells) {
                if (cell.kind() != Kind.NUMBER) {
                    problem(SequenceProblem.WRONG_TYPE, cell.pointer());
                    good = false;
                }
            }
            if (!good) {
                return previous;
            }
            long time = -1;
            Long t = integer(cells[0].text());
            if (t == null) {
                problem(SequenceProblem.INVALID_VALUE, cells[0].pointer());
                good = false;
            } else {
                time = t;
                if (previous >= 0 && t < previous) {
                    problem(SequenceProblem.TIME_ORDER, cells[0].pointer());
                    good = false;
                }
            }
            Long d = integer(cells[1].text());
            Long c = integer(cells[2].text());
            DeviceDraft device = null;
            ControlDraft control = null;
            if (d == null) {
                problem(SequenceProblem.INVALID_VALUE, cells[1].pointer());
                good = false;
            } else if (devicesKnown) {
                if (d >= devices.size()) {
                    problem(SequenceProblem.INVALID_REFERENCE, cells[1].pointer());
                    good = false;
                } else {
                    device = devices.get((int) (long) d);
                }
            }
            if (c == null) {
                problem(SequenceProblem.INVALID_VALUE, cells[2].pointer());
                good = false;
            } else if (device != null) {
                if (c >= device.controls.size()) {
                    problem(SequenceProblem.INVALID_REFERENCE, cells[2].pointer());
                    good = false;
                } else {
                    control = device.controls.get((int) (long) c);
                }
            }
            Integer v = decimal(cells[3].text());
            if (v == null || !inRange(control, cells[3].text(), v)) {
                problem(SequenceProblem.INVALID_VALUE, cells[3].pointer());
                good = false;
            }
            if (good && stored) {
                sink.add(time, (int) (long) d, (int) (long) c, v);
            } else {
                stored = false;
            }
            return t == null ? previous : time;
        }

        /** The value fits the type of the control (no check when the control is not known). */
        private static boolean inRange(ControlDraft control, String text, int value) {
            if (control == null || control.type == null) {
                return true;
            }
            return switch (control.type) {
                case AXIS -> true;
                case TRIGGER -> value >= 0;
                case BUTTON -> text.indexOf('.') < 0 && (value == 0 || value == MILLIONTHS);
            };
        }
    }
}
