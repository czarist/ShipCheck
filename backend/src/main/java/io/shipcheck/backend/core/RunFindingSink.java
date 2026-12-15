package io.shipcheck.backend.core;

import io.shipcheck.backend.module.FindingCodeSpec;
import io.shipcheck.backend.module.FindingDraft;
import io.shipcheck.backend.module.FindingSink;
import io.shipcheck.backend.module.InvalidFindingException;
import io.shipcheck.backend.module.ModuleDescriptor;
import io.shipcheck.backend.module.ParamSpec;
import io.shipcheck.backend.module.ParamType;
import io.shipcheck.backend.module.Severity;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * The sink of one module in one run (docs/module-interface.md, "What a module emits" and "Per run",
 * step 5). It validates every draft against the module's descriptor, replaces control characters in
 * file-derived text, keeps for each code the findings with the smallest canonical key up to the cap and
 * counts the rest. {@link #result()} gives what the core stores, in canonical order, and which codes
 * overflowed, so what is kept does not depend on the order the module found things in.
 *
 * <p>The canonical key, compared ordinally by code point, is: {@code path} (missing first),
 * {@code line} (missing first), {@code code}, the params as JSON with sorted member names. Equal keys
 * keep emission order.
 */
public final class RunFindingSink implements FindingSink {

    /** Findings kept per code and run (docs/api.md, "Findings are capped"). */
    public static final int KEPT_PER_CODE = 1000;

    static final int MAX_PATH_CHARACTERS = 1024;
    static final int MAX_PARAM_STRING_CHARACTERS = 1024;
    static final int MAX_EXCERPT_CHARACTERS = 500;

    /** Items of a list param (docs/module-interface.md, "What a module emits"). */
    static final int MAX_LIST_ITEMS = 100;

    /** UTF-8 bytes of the params of one finding as canonical JSON: a finding is a short record, not a place for a file. */
    static final int MAX_PARAMS_BYTES = 8192;

    /** A finding as it is stored: validated, sanitized, params in a canonical shape. */
    public record Stored(
            String code, Severity severity, Map<String, Object> params, String path, Integer line, String excerpt) {}

    /** A code that had more findings than the cap: {@code dropped} were not stored. */
    public record Overflow(String code, int kept, long dropped) {}

    public record Result(List<Stored> findings, List<Overflow> overflows) {}

    private record Entry(Stored stored, String paramsJson, long sequence) {}

    private static final Comparator<Entry> CANONICAL_ORDER = (a, b) -> {
        int result = compareNullsFirst(a.stored.path, b.stored.path, Text::compareCodePoints);
        if (result == 0) {
            result = compareNullsFirst(a.stored.line, b.stored.line, Integer::compare);
        }
        if (result == 0) {
            result = Text.compareCodePoints(a.stored.code, b.stored.code);
        }
        if (result == 0) {
            result = Text.compareCodePoints(a.paramsJson, b.paramsJson);
        }
        return result != 0 ? result : Long.compare(a.sequence, b.sequence);
    };

    private final Map<String, FindingCodeSpec> specs = new HashMap<>();
    private final int cap;
    private final boolean entryNames;
    private final Map<String, PriorityQueue<Entry>> kept = new HashMap<>();
    private final Map<String, Long> dropped = new HashMap<>();
    /** Guards the sink: a module may emit from several threads, and the pipeline closes and reads it from another. */
    private final ReentrantLock lock = new ReentrantLock();
    private long sequence;
    private volatile boolean closed;

    public RunFindingSink(ModuleDescriptor descriptor) {
        this(descriptor, KEPT_PER_CODE, false);
    }

    RunFindingSink(ModuleDescriptor descriptor, int cap) {
        this(descriptor, cap, false);
    }

    private RunFindingSink(ModuleDescriptor descriptor, int cap, boolean entryNames) {
        this.cap = cap;
        this.entryNames = entryNames;
        for (FindingCodeSpec spec : descriptor.findingCodes()) {
            specs.put(spec.code(), spec);
        }
    }

    /**
     * The sink of the built-in module {@code core} for the ingestion (docs/module-interface.md, "The core's own
     * findings"): the same descriptor check, cap and canonical order as a module's, but the path of a finding is
     * the name of an entry that is not in the inventory, so it need not be a normalized relative path. It is
     * cut at 1024 code points and loses its control characters like any file-derived text, and an absolute
     * name or one with a {@code ..} segment is refused: the ingestion passes {@code null} for those.
     */
    public static RunFindingSink forIngestion(ModuleDescriptor core) {
        return new RunFindingSink(core, KEPT_PER_CODE, true);
    }

    @Override
    public void emit(FindingDraft draft) {
        if (closed) {
            return;
        }
        // Everything that touches what the module supplied (its params map and lists, whose methods are its own code)
        // runs here, before the lock: a map whose get() never returns blocks this thread of the module and nobody else,
        // so the pipeline can still close the sink and read its result. Under the lock there are only our own objects.
        Stored stored = validate(draft);
        String paramsJson = canonicalJson(stored.params);
        if (paramsJson.getBytes(StandardCharsets.UTF_8).length > MAX_PARAMS_BYTES) {
            throw new InvalidFindingException("the params are longer than 8192 bytes (code " + stored.code + ")");
        }
        lock.lock();
        try {
            if (closed) {
                return;
            }
            Entry entry = new Entry(stored, paramsJson, sequence++);
            PriorityQueue<Entry> queue =
                    kept.computeIfAbsent(stored.code, code -> new PriorityQueue<>(CANONICAL_ORDER.reversed()));
            if (queue.size() < cap) {
                queue.add(entry);
                return;
            }
            // Full: the largest key goes, whether it is the new one or one kept so far.
            dropped.merge(stored.code, 1L, Long::sum);
            if (CANONICAL_ORDER.compare(entry, queue.peek()) < 0) {
                queue.poll();
                queue.add(entry);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Later emissions are ignored (the module's time budget ended and the pipeline went on). */
    public void close() {
        lock.lock();
        try {
            closed = true;
        } finally {
            lock.unlock();
        }
    }

    public Result result() {
        lock.lock();
        try {
            List<Entry> all = new ArrayList<>();
            kept.values().forEach(all::addAll);
            all.sort(CANONICAL_ORDER);
            List<Overflow> overflows = dropped.entrySet().stream()
                    .map(entry -> new Overflow(entry.getKey(), cap, entry.getValue()))
                    .sorted(Comparator.comparing(Overflow::code, Text::compareCodePoints))
                    .toList();
            return new Result(all.stream().map(Entry::stored).toList(), overflows);
        } finally {
            lock.unlock();
        }
    }

    // ---- validation ------------------------------------------------------------------------

    private Stored validate(FindingDraft draft) {
        FindingCodeSpec spec = draft.code() == null ? null : specs.get(draft.code());
        if (spec == null) {
            throw new InvalidFindingException("the code is not declared by the module");
        }
        if (draft.severity() == null || !spec.severities().contains(draft.severity())) {
            throw new InvalidFindingException("the severity is not declared for the code " + spec.code());
        }
        Map<String, Object> params = validateParams(spec, draft.params());
        String path = draft.path();
        if (path != null && entryNames) {
            if (path.startsWith("/") || java.util.Arrays.asList(path.split("/", -1)).contains("..")) {
                throw new InvalidFindingException("the path of an entry is absolute or climbs out of the root (code " + spec.code() + ")");
            }
            path = Text.replaceControls(Text.truncate(path, MAX_PATH_CHARACTERS));
        } else if (path != null) {
            if (!isNormalizedRelativePath(path)) {
                throw new InvalidFindingException("the path is not a normalized relative path (code " + spec.code() + ")");
            }
            path = Text.replaceControls(path);
        }
        if (draft.line() != null && draft.line() < 1) {
            throw new InvalidFindingException("the line is below 1 (code " + spec.code() + ")");
        }
        String excerpt = draft.excerpt();
        if (excerpt != null) {
            if (Text.length(excerpt) > MAX_EXCERPT_CHARACTERS) {
                throw new InvalidFindingException("the excerpt is longer than 500 characters (code " + spec.code() + ")");
            }
            excerpt = Text.replaceControls(excerpt);
        }
        return new Stored(spec.code(), draft.severity(), params, path, draft.line(), excerpt);
    }

    /** {@code /} separators, no leading {@code /} or {@code ./}, no {@code ..}, no empty segment, at most 1024 characters. */
    static boolean isNormalizedRelativePath(String path) {
        if (path.isEmpty() || Text.length(path) > MAX_PATH_CHARACTERS) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> validateParams(FindingCodeSpec spec, Map<String, Object> submitted) {
        Map<String, ParamSpec> declared = new HashMap<>();
        spec.params().forEach(param -> declared.put(param.name(), param));
        Map<String, Object> clean = new TreeMap<>();
        for (Map.Entry<String, Object> param : submitted.entrySet()) {
            ParamSpec paramSpec = declared.get(param.getKey());
            if (paramSpec == null) {
                throw new InvalidFindingException("a param is not declared for the code " + spec.code());
            }
            clean.put(paramSpec.name(), validateValue(spec.code(), paramSpec, param.getValue()));
        }
        for (ParamSpec param : spec.params()) {
            if (param.required() && !clean.containsKey(param.name())) {
                throw new InvalidFindingException(
                        "the required param '" + param.name() + "' is missing (code " + spec.code() + ")");
            }
        }
        return clean;
    }

    private static Object validateValue(String code, ParamSpec spec, Object value) {
        ParamType type = spec.type();
        return switch (type) {
            case STRING -> text(code, spec, value);
            case INTEGER -> integer(code, spec, value);
            case NUMBER -> number(code, spec, value);
            case BOOLEAN -> {
                if (!(value instanceof Boolean)) {
                    throw wrongType(code, spec);
                }
                yield value;
            }
            case STRING_LIST -> list(code, spec, value, item -> text(code, spec, item));
            case INTEGER_LIST -> list(code, spec, value, item -> integer(code, spec, item));
            case NUMBER_LIST -> list(code, spec, value, item -> number(code, spec, item));
        };
    }

    private static List<Object> list(String code, ParamSpec spec, Object value, Function<Object, Object> item) {
        if (!(value instanceof List<?> items)) {
            throw wrongType(code, spec);
        }
        if (items.size() > MAX_LIST_ITEMS) {
            throw new InvalidFindingException(
                    "the param '" + spec.name() + "' has more than 100 items (code " + code + ")");
        }
        List<Object> clean = new ArrayList<>(items.size());
        for (Object element : items) {
            clean.add(item.apply(element));
        }
        return List.copyOf(clean);
    }

    private static String text(String code, ParamSpec spec, Object value) {
        if (!(value instanceof String string)) {
            throw wrongType(code, spec);
        }
        if (Text.length(string) > MAX_PARAM_STRING_CHARACTERS) {
            throw new InvalidFindingException(
                    "the param '" + spec.name() + "' is longer than 1024 characters (code " + code + ")");
        }
        if (!spec.values().isEmpty() && !spec.values().contains(string)) {
            throw new InvalidFindingException(
                    "the param '" + spec.name() + "' is not one of its declared values (code " + code + ")");
        }
        return Text.replaceControls(string);
    }

    private static Long integer(String code, ParamSpec spec, Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        throw wrongType(code, spec);
    }

    private static Number number(String code, ParamSpec spec, Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        if ((value instanceof Double || value instanceof Float) && Double.isFinite(((Number) value).doubleValue())) {
            return ((Number) value).doubleValue();
        }
        throw wrongType(code, spec);
    }

    private static InvalidFindingException wrongType(String code, ParamSpec spec) {
        return new InvalidFindingException(
                "the param '" + spec.name() + "' does not have the declared type " + spec.type() + " (code " + code + ")");
    }

    // ---- canonical order -------------------------------------------------------------------

    private static <T> int compareNullsFirst(T a, T b, Comparator<T> comparator) {
        if (a == null || b == null) {
            return a == b ? 0 : a == null ? -1 : 1;
        }
        return comparator.compare(a, b);
    }

    /** The params as JSON with the member names sorted: the form that is compared and the form that is stored. */
    public static String canonicalJson(Map<String, Object> params) {
        StringBuilder out = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> param : new TreeMap<>(params).entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            quote(out, param.getKey());
            out.append(':');
            write(out, param.getValue());
        }
        return out.append('}').toString();
    }

    private static void write(StringBuilder out, Object value) {
        if (value instanceof String string) {
            quote(out, string);
        } else if (value instanceof List<?> items) {
            out.append('[');
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(out, items.get(i));
            }
            out.append(']');
        } else {
            out.append(value);
        }
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
