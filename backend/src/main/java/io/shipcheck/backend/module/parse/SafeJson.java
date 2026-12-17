package io.shipcheck.backend.module.parse;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;

/**
 * The one door through which a module reads JSON from an input (docs/module-interface.md, "What a module receives";
 * docs/manifest.md, 3.1 and 3.8). A thin layer over the streaming parser of Jackson: no data binding, no object
 * mapper, no default typing, nothing that names a class, so a document can only ever be data. It hands the caller
 * <em>events</em>, never a tree of untrusted size, and refuses what the profile refuses:
 *
 * <ul>
 *   <li>bytes: decoded as UTF-8 by a decoder that reports what it cannot decode (never one that replaces it); one
 *       leading byte order mark is skipped; a UTF-16 or UTF-32 byte order mark, a NUL byte, an invalid sequence and a
 *       lone surrogate written as an escape are {@link Problem#ENCODING};
 *   <li>syntax: exactly RFC 8259 (no comments, trailing commas, single quotes, unquoted names, {@code NaN}, raw control
 *       characters in a string, anything after the top-level value), else {@link Problem#SYNTAX} with the line;
 *   <li>a member name that occurs twice in one object, at any level, is {@link Problem#DUPLICATE_KEY};
 *   <li>numbers are delivered as their text and never converted, so no big number is ever built; a leading zero is
 *       not a syntax error here but a number whose text the caller refuses;
 *   <li>limits given by the caller: document length, nesting depth, string and name length in code points.
 * </ul>
 *
 * The first problem ends the read: a {@link JsonException} names it, and nothing else of the document is used.
 */
public final class SafeJson {

    /** Why a document was refused at the token level (docs/manifest.md, 3.8, step 2). */
    public enum Problem {
        SYNTAX,
        ENCODING,
        TOO_LARGE,
        TOO_DEEP,
        DUPLICATE_KEY,
        TOO_LONG
    }

    /** The kind of an event. {@code NAME} is the name of a member, the next event is its value. */
    public enum Kind {
        START_OBJECT,
        END_OBJECT,
        START_ARRAY,
        END_ARRAY,
        NAME,
        STRING,
        NUMBER,
        TRUE,
        FALSE,
        NULL
    }

    /**
     * @param maxBytes the longest document, in bytes
     * @param maxDepth the deepest nesting of arrays and objects (the top-level value is at depth 1)
     * @param maxStringCodePoints the longest string or member name, counted in code points after unescaping
     */
    public record Limits(int maxBytes, int maxDepth, int maxStringCodePoints) {}

    /**
     * One event. {@code text} is the name, the string or the text of the number, and {@code null} for the others.
     * {@code pointer} is the RFC 6901 pointer of the value (of the member, for a name; of the container, for its
     * end), as long as the document makes it, so a caller cuts it where it must.
     */
    public record Event(Kind kind, String text, String pointer) {}

    /** The problem, the 1-based line of a syntax error (0 for the others) and, for a duplicate, the pointer of the second one. */
    public static final class JsonException extends Exception {

        private static final long serialVersionUID = 1L;

        private final Problem problem;
        private final int line;
        private final String pointer;

        /** For a caller that applies a rule of its own at the token level (a number that its profile skips unread). */
        public JsonException(Problem problem, int line, String pointer) {
            super(problem.name(), null, false, false);
            this.problem = problem;
            this.line = line;
            this.pointer = pointer;
        }

        public Problem problem() {
            return problem;
        }

        public int line() {
            return line;
        }

        public String pointer() {
            return pointer;
        }
    }

    private static final JsonFactory FACTORY = JsonFactory.builder()
            // a number with a leading zero is a number whose text the profile refuses (invalid_value), not a syntax error
            .enable(JsonReadFeature.ALLOW_LEADING_ZEROS_FOR_NUMBERS)
            // the length of a number is the caller's rule; the document length bounds it anyway
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNumberLength(Integer.MAX_VALUE)
                    .maxStringLength(Integer.MAX_VALUE)
                    // so is the length of a name: the caller's limit makes it TOO_LONG, not the parser's default a syntax error
                    .maxNameLength(Integer.MAX_VALUE)
                    .build())
            .build();

    private SafeJson() {}

    /**
     * Decodes the document and returns a reader of its events.
     *
     * @throws JsonException {@code TOO_LARGE} or {@code ENCODING}
     */
    public static Reader open(byte[] bytes, Limits limits) throws JsonException {
        if (bytes.length > limits.maxBytes()) {
            throw new JsonException(Problem.TOO_LARGE, 0, "");
        }
        return new Reader(decode(bytes), limits);
    }

    // ---- bytes to text -------------------------------------------------------------------------

    private static String decode(byte[] bytes) throws JsonException {
        if (startsWith(bytes, 0x00, 0x00, 0xFE, 0xFF)
                || startsWith(bytes, 0xFF, 0xFE, 0x00, 0x00)
                || startsWith(bytes, 0xFE, 0xFF)
                || startsWith(bytes, 0xFF, 0xFE)) {
            throw new JsonException(Problem.ENCODING, 0, "");
        }
        int from = startsWith(bytes, 0xEF, 0xBB, 0xBF) ? 3 : 0;
        for (int i = from; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                throw new JsonException(Problem.ENCODING, 0, "");
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, from, bytes.length - from))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new JsonException(Problem.ENCODING, 0, "");
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xFF) != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    // ---- the events ----------------------------------------------------------------------------

    /**
     * The member names of one object, kept so that a repeated name is found, in a compact form: the characters of all
     * the names in one array and an open-addressing table of indexes, so that an object of a million short names
     * costs a small multiple of the length of the names themselves and not a {@code String} and a map node for each
     * one (docs/manifest.md, section 7, "wide objects"). An object with few names allocates almost nothing. The hash of
     * a name is not stored: the table is rebuilt from the characters when it grows, so the big arrays are the
     * characters, the starts and the table (B18: a stored 64-bit hash per name was a fourth 8 MiB array for 700000
     * names, and in a 64 MB heap of the G1 collector, where each such array takes whole 1 MB regions, the next doubling
     * found no room in some runs).
     *
     * <p>The names come from the document, so the hash must not be one that a document can make collide: it is a
     * polynomial hash modulo the prime 2^61 - 1 with a base drawn at random for each object, for which two different
     * names collide with a probability of at most their length over 2^61 whatever the document says (a flood of
     * equal {@code String.hashCode} values, as {@code Aa} and {@code BB}, does not slow the table down).
     */
    private static final class NameSet {
        private static final long PRIME = (1L << 61) - 1;
        /** The base of each table is drawn from here: a document must not be able to predict it. Thread safe. */
        private static final java.security.SecureRandom SEED = new java.security.SecureRandom();

        private long base;
        private int[] slots;
        private int[] offsets;
        private char[] pool;
        private int count;

        /** @return false when the name was already there */
        boolean add(String name) {
            if (slots == null) {
                base = 1_000_003L + (SEED.nextLong() >>> 4) % (PRIME - 2_000_006L);
                slots = new int[8];
                offsets = new int[5];
                pool = new char[32];
            }
            int mask = slots.length - 1;
            int slot = slotOf(hash(name), mask);
            while (slots[slot] != 0) {
                if (sameAs(slots[slot] - 1, name)) {
                    return false;
                }
                slot = (slot + 1) & mask;
            }
            int start = offsets[count];
            int end = start + name.length();
            if (end > pool.length) {
                pool = Arrays.copyOf(pool, (int) Math.min(Integer.MAX_VALUE - 8, Math.max(end, pool.length * 2L)));
            }
            name.getChars(0, name.length(), pool, start);
            count++;
            if (count + 1 >= offsets.length) {
                offsets = Arrays.copyOf(offsets, offsets.length * 2);
            }
            offsets[count] = end;
            slots[slot] = count;
            if (count * 2 > slots.length) {
                grow();
            }
            return true;
        }

        private boolean sameAs(int index, String name) {
            int start = offsets[index];
            int length = offsets[index + 1] - start;
            if (length != name.length()) {
                return false;
            }
            for (int i = 0; i < length; i++) {
                if (pool[start + i] != name.charAt(i)) {
                    return false;
                }
            }
            return true;
        }

        private void grow() {
            int[] bigger = new int[slots.length * 2];
            int mask = bigger.length - 1;
            for (int index = 0; index < count; index++) {
                int slot = slotOf(hashOfStored(index), mask);
                while (bigger[slot] != 0) {
                    slot = (slot + 1) & mask;
                }
                bigger[slot] = index + 1;
            }
            slots = bigger;
        }

        private long hash(String name) {
            long hash = 0;
            for (int i = 0; i < name.length(); i++) {
                hash = (multiply(hash, base) + name.charAt(i) + 1) % PRIME;
            }
            // the length is part of the hash, so a name and the same name with trailing characters whose value is zero differ
            return (multiply(hash, base) + name.length()) % PRIME;
        }

        /** The same hash, of a name already in the pool: it must give what {@link #hash(String)} gave when it was added. */
        private long hashOfStored(int index) {
            int start = offsets[index];
            int length = offsets[index + 1] - start;
            long hash = 0;
            for (int i = 0; i < length; i++) {
                hash = (multiply(hash, base) + pool[start + i] + 1) % PRIME;
            }
            return (multiply(hash, base) + length) % PRIME;
        }

        /** {@code a * b mod (2^61 - 1)} for {@code a, b < 2^61 - 1}, without a 128-bit type. */
        private static long multiply(long a, long b) {
            long high = Math.multiplyHigh(a, b);
            long low = a * b;
            long sum = (low & PRIME) + (low >>> 61) + (high << 3);
            sum = (sum & PRIME) + (sum >>> 61);
            return sum >= PRIME ? sum - PRIME : sum;
        }

        private static int slotOf(long hash, int mask) {
            long mixed = hash * 0x9E3779B97F4A7C15L;
            return (int) (mixed >>> 32) & mask;
        }
    }

    /** Pulls the events of one document. Not thread safe. Closing it releases the parser. */
    public static final class Reader implements AutoCloseable {

        private static final class Frame {
            final boolean object;
            final String prefix;
            final NameSet names;
            String name = "";
            long index;

            Frame(boolean object, String prefix) {
                this.object = object;
                this.prefix = prefix;
                this.names = object ? new NameSet() : null;
            }

            String childPointer() {
                return object ? prefix + "/" + escape(name) : prefix + "/" + index++;
            }
        }

        private final String text;
        private final Limits limits;
        private final JsonParser parser;
        private final Deque<Frame> stack = new ArrayDeque<>();
        private boolean rootDone;
        private boolean finished;

        Reader(String text, Limits limits) {
            this.text = text;
            this.limits = limits;
            this.parser = FACTORY.createParser(ObjectReadContext.empty(), text);
        }

        /** The next event, or {@code null} when the document is complete and nothing follows it. */
        public Event next() throws JsonException {
            if (finished) {
                return null;
            }
            if (rootDone) {
                finished = true;
                if (token() != null) {
                    throw syntax(offset());
                }
                return null;
            }
            JsonToken token = token();
            if (token == null) {
                // an empty document, or one that ended inside a value (the parser reports the latter itself)
                throw syntax(text.length());
            }
            Event event;
            try {
                event = event(token);
            } catch (JacksonException e) {
                // a string is read when it is asked for, so its errors (a raw control character, a bad escape) come here
                throw failure(e);
            }
            if (stack.isEmpty() && isComplete(event.kind())) {
                rootDone = true;
            }
            return event;
        }

        private static boolean isComplete(Kind kind) {
            return kind != Kind.START_OBJECT && kind != Kind.START_ARRAY && kind != Kind.NAME;
        }

        private JsonToken token() throws JsonException {
            try {
                return parser.nextToken();
            } catch (JacksonException e) {
                throw failure(e);
            }
        }

        /**
         * What the parser refused: a surrogate that is not half of a pair (the parser says so only for a name; a string
         * with one is delivered, and {@code checked} refuses it) is an encoding problem, anything else is syntax.
         */
        private JsonException failure(JacksonException e) {
            String message = e.getOriginalMessage();
            if (message != null && message.toLowerCase(java.util.Locale.ROOT).contains("surrogate")) {
                return new JsonException(Problem.ENCODING, 0, "");
            }
            return syntax(e.getLocation() == null ? offset() : (int) e.getLocation().getCharOffset());
        }

        private int offset() {
            return (int) Math.min(parser.currentLocation().getCharOffset(), text.length());
        }

        private Event event(JsonToken token) throws JsonException {
            switch (token) {
                case START_OBJECT -> {
                    return start(Kind.START_OBJECT, true);
                }
                case START_ARRAY -> {
                    return start(Kind.START_ARRAY, false);
                }
                case END_OBJECT -> {
                    return new Event(Kind.END_OBJECT, null, stack.pop().prefix);
                }
                case END_ARRAY -> {
                    return new Event(Kind.END_ARRAY, null, stack.pop().prefix);
                }
                case PROPERTY_NAME -> {
                    String name = checked(parser.currentName());
                    Frame frame = stack.peek();
                    String pointer = frame.prefix + "/" + escape(name);
                    if (!frame.names.add(name)) {
                        throw new JsonException(Problem.DUPLICATE_KEY, 0, pointer);
                    }
                    frame.name = name;
                    return new Event(Kind.NAME, name, pointer);
                }
                case VALUE_STRING -> {
                    return new Event(Kind.STRING, checked(parser.getString()), value());
                }
                case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> {
                    return new Event(Kind.NUMBER, rawNumber(), value());
                }
                case VALUE_TRUE -> {
                    return new Event(Kind.TRUE, null, value());
                }
                case VALUE_FALSE -> {
                    return new Event(Kind.FALSE, null, value());
                }
                case VALUE_NULL -> {
                    return new Event(Kind.NULL, null, value());
                }
                default -> throw syntax(offset());
            }
        }

        /**
         * The number exactly as the document spells it. The parser drops the leading zeros that it was told to allow, and
         * the profile must see them (docs/manifest.md, 3.1: a leading zero is a number the caller refuses).
         */
        private String rawNumber() {
            int start = (int) parser.currentTokenLocation().getCharOffset();
            int end = Math.max(start, 0);
            while (end < text.length() && "0123456789+-.eE".indexOf(text.charAt(end)) >= 0) {
                end++;
            }
            return start >= 0 && end > start ? text.substring(start, end) : parser.getString();
        }

        private Event start(Kind kind, boolean object) throws JsonException {
            String pointer = value();
            if (stack.size() + 1 > limits.maxDepth()) {
                throw new JsonException(Problem.TOO_DEEP, 0, pointer);
            }
            stack.push(new Frame(object, pointer));
            return new Event(kind, null, pointer);
        }

        /** The pointer of the value that begins now: the root, a member of the object, or the next item of the array. */
        private String value() {
            Frame frame = stack.peek();
            return frame == null ? "" : frame.childPointer();
        }

        /** A string or a name: within the limit, and one that UTF-8 can hold. The length is checked first. */
        private String checked(String string) throws JsonException {
            if (string.length() > limits.maxStringCodePoints() * 2
                    || string.codePointCount(0, string.length()) > limits.maxStringCodePoints()) {
                throw new JsonException(Problem.TOO_LONG, 0, "");
            }
            for (int i = 0; i < string.length(); ) {
                int codePoint = string.codePointAt(i);
                if (Character.getType(codePoint) == Character.SURROGATE) {
                    throw new JsonException(Problem.ENCODING, 0, "");
                }
                i += Character.charCount(codePoint);
            }
            return string;
        }

        private JsonException syntax(int offset) {
            return new JsonException(Problem.SYNTAX, lineOf(text, offset), "");
        }

        @Override
        public void close() {
            parser.close();
        }
    }

    // ---- lines and pointers --------------------------------------------------------------------

    /**
     * The 1-based line of a character offset. A line ends at LF, CRLF or a lone CR (each is one terminator); the byte
     * order mark was never part of the text. An error at or after the end of the document is on the last line, so one
     * terminator that ends the document does not start another.
     */
    static int lineOf(String text, int offset) {
        int length = text.length();
        int end = Math.max(0, Math.min(offset, length));
        if (offset >= length && length > 0) {
            char last = text.charAt(length - 1);
            if (last == '\n' && length > 1 && text.charAt(length - 2) == '\r') {
                end = length - 2;
            } else if (last == '\n' || last == '\r') {
                end = length - 1;
            }
        }
        int line = 1;
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                line++;
            } else if (c == '\r') {
                line++;
                if (i + 1 < end && text.charAt(i + 1) == '\n') {
                    i++;
                }
            }
        }
        return line;
    }

    /** RFC 6901: {@code ~} is {@code ~0} and {@code /} is {@code ~1}. */
    static String escape(String name) {
        if (name.indexOf('~') < 0 && name.indexOf('/') < 0) {
            return name;
        }
        return name.replace("~", "~0").replace("/", "~1");
    }
}
