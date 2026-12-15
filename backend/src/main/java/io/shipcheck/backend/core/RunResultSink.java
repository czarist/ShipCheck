package io.shipcheck.backend.core;

import io.shipcheck.backend.module.InvalidResultException;
import io.shipcheck.backend.module.ResultSink;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * The result sink of one module in one run (docs/module-interface.md, "The result document"): the same kind of door as
 * the finding sink. It refuses a document that breaks the rules, replaces control characters and lone surrogates in
 * every string, and keeps the document as canonical JSON (member names sorted, no white space), the form in which its
 * size is measured and which is handed to the database. The column of the database is {@code jsonb}, which does not
 * keep the order of the members: what a client reads is the same JSON object, not the same text.
 *
 * <p>The tree is checked and copied before the lock is taken, so a map or a list of the module whose methods never
 * return blocks the thread of the module and nobody else; what is under the lock are the sink's own objects.
 */
public final class RunResultSink implements ResultSink {

    static final int MAX_DEPTH = 8;
    static final int MAX_VALUES = 10_000;
    static final int MAX_NAME_CHARACTERS = 40;
    static final int MAX_STRING_CHARACTERS = 1024;
    static final int MAX_DOCUMENT_BYTES = 64 * 1024;

    /** A document as it is handed to the store: the schema it was put under and its canonical JSON text. */
    public record Stored(String schema, String json) {}

    private final Pattern schemaPattern;
    private final ReentrantLock lock = new ReentrantLock();
    private Stored stored;
    private boolean closed;

    /** @param moduleId the id of the module the sink belongs to: the namespace of every schema it accepts */
    public RunResultSink(String moduleId) {
        this.schemaPattern = Pattern.compile("^" + Pattern.quote(moduleId) + "\\.[a-z][a-z0-9_]*/[1-9][0-9]*$");
    }

    @Override
    public void put(String schema, Map<String, Object> document) {
        if (schema == null || schema.length() > 100 || !schemaPattern.matcher(schema).matches()) {
            throw new InvalidResultException("the schema is not <moduleId>.<name>/<version>");
        }
        if (document == null) {
            throw new InvalidResultException("the document is missing");
        }
        Budget budget = new Budget();
        Map<String, Object> clean = copyObject(document, 1, budget);
        StringBuilder json = new StringBuilder();
        CanonicalJson.write(json, clean);
        String text = json.toString();
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_DOCUMENT_BYTES) {
            throw new InvalidResultException("the document is longer than 64 KiB as canonical JSON");
        }
        lock.lock();
        try {
            if (closed) {
                return;
            }
            if (stored != null && !stored.schema().equals(schema)) {
                throw new InvalidResultException("the module already put a document with another schema");
            }
            stored = new Stored(schema, text);
        } finally {
            lock.unlock();
        }
    }

    /** Later calls are ignored (the module's time budget ended and the pipeline went on). */
    public void close() {
        lock.lock();
        try {
            closed = true;
        } finally {
            lock.unlock();
        }
    }

    /** What the module put, if it did. */
    public Optional<Stored> result() {
        lock.lock();
        try {
            return Optional.ofNullable(stored);
        } finally {
            lock.unlock();
        }
    }

    // ---- validation ------------------------------------------------------------------------

    private static final class Budget {
        int values;

        void spend() {
            if (++values > MAX_VALUES) {
                throw new InvalidResultException("the document has more than 10000 values");
            }
        }
    }

    private static Map<String, Object> copyObject(Map<?, ?> source, int depth, Budget budget) {
        if (depth > MAX_DEPTH) {
            throw new InvalidResultException("the document is nested deeper than 8 levels");
        }
        Map<String, Object> clean = new TreeMap<>();
        for (Map.Entry<?, ?> member : source.entrySet()) {
            if (!(member.getKey() instanceof String name)) {
                throw new InvalidResultException("a member name is not a string");
            }
            if (name.isEmpty() || Text.length(name) > MAX_NAME_CHARACTERS) {
                throw new InvalidResultException("a member name is empty or longer than 40 characters");
            }
            budget.spend();
            String cleanName = Text.replaceControls(name);
            if (clean.containsKey(cleanName)) {
                throw new InvalidResultException("two member names are the same once sanitized");
            }
            clean.put(cleanName, copyValue(member.getValue(), depth, budget));
        }
        return clean;
    }

    private static Object copyValue(Object value, int depth, Budget budget) {
        if (value == null || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Long) {
            return value;
        }
        if (value instanceof Integer number) {
            return number.longValue();
        }
        if (value instanceof String string) {
            if (Text.length(string) > MAX_STRING_CHARACTERS) {
                throw new InvalidResultException("a string is longer than 1024 characters");
            }
            return Text.replaceControls(string);
        }
        if (value instanceof Map<?, ?> map) {
            return copyObject(map, depth + 1, budget);
        }
        if (value instanceof List<?> items) {
            if (depth + 1 > MAX_DEPTH) {
                throw new InvalidResultException("the document is nested deeper than 8 levels");
            }
            List<Object> clean = new ArrayList<>(Math.min(items.size(), 1024));
            for (Object item : items) {
                budget.spend();
                clean.add(copyValue(item, depth + 1, budget));
            }
            return Collections.unmodifiableList(clean);
        }
        throw new InvalidResultException("a value is not a map, a list, a string, an integer, a boolean or null");
    }
}
