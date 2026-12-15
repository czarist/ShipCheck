package io.shipcheck.backend.core;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The canonical JSON of a finding's params and of a result document: member names sorted (by UTF-16 unit, which
 * is the order of {@code String.compareTo} and the same for every run), no white space, strings escaped only where
 * JSON requires it. It is the form that is compared, measured and stored, so equal content is equal text.
 */
final class CanonicalJson {

    private CanonicalJson() {}

    static String of(Map<String, Object> object) {
        StringBuilder out = new StringBuilder();
        write(out, object);
        return out.toString();
    }

    static void write(StringBuilder out, Object value) {
        if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<String, Object> member : sorted(map).entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                quote(out, member.getKey());
                out.append(':');
                write(out, member.getValue());
            }
            out.append('}');
        } else if (value instanceof String string) {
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> sorted(Map<?, ?> map) {
        return new TreeMap<>((Map<String, Object>) map);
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
