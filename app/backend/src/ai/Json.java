package ai;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small strict JSON codec for the dependency-free Java 17 backend.
 * Rejects duplicate keys, trailing data, invalid numbers and excessive nesting.
 */
// AI-assisted with Codex: the network boundary parses structured data, never executable text.
final class Json {
    private Json() { }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object value, StringBuilder out) {
        if (value == null) { out.append("null"); }
        else if (value instanceof String s) {
            validUnicode(s);
            out.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
                    case '\n' -> out.append("\\n");
                    case '\r' -> out.append("\\r");
                    case '\t' -> out.append("\\t");
                    default -> {
                        if (c < 32 || Character.isSurrogate(c)) {
                            out.append(String.format("\\u%04x", (int) c));
                        } else { out.append(c); }
                    }
                }
            }
            out.append('"');
        } else if (value instanceof Boolean || value instanceof Number) {
            String text = value.toString();
            if (value instanceof Number && (text.equals("NaN") || text.contains("Infinity"))) {
                throw new IllegalArgumentException("JSON numbers must be finite.");
            }
            out.append(text);
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String)) { throw invalid(); }
                if (!first) { out.append(','); }
                first = false;
                write(entry.getKey(), out); out.append(':'); write(entry.getValue(), out);
            }
            out.append('}');
        } else if (value instanceof Iterable<?> items) {
            out.append('[');
            boolean first = true;
            for (Object item : items) {
                if (!first) { out.append(','); }
                first = false; write(item, out);
            }
            out.append(']');
        } else { throw invalid(); }
    }

    static Object read(String text) {
        if (text == null || text.length() > 1_000_000) { throw invalid(); }
        Parser parser = new Parser(text);
        Object value = parser.value(0);
        parser.space();
        if (parser.index != text.length()) { throw invalid(); }
        return value;
    }

    static Map<String, Object> object(Object value) {
        if (!(value instanceof Map<?, ?> map)) { throw invalid(); }
        Map<String, Object> result = new LinkedHashMap<>();
        for (var entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) { throw invalid(); }
            result.put(key, entry.getValue());
        }
        return result;
    }

    static List<?> array(Object value) {
        if (!(value instanceof List<?> list)) { throw invalid(); }
        return list;
    }

    static String string(Object value) {
        if (!(value instanceof String text)) { throw invalid(); }
        return text;
    }

    private static IllegalArgumentException invalid() {
        // Never echo provider content (or a credential) in parsing errors.
        return new IllegalArgumentException("Invalid JSON structure.");
    }

    private static void validUnicode(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= text.length() || !Character.isLowSurrogate(text.charAt(i))) { throw invalid(); }
            } else if (Character.isLowSurrogate(c)) { throw invalid(); }
        }
    }

    private static final class Parser {
        private final String text;
        private int index;
        Parser(String text) { this.text = text; }
        void space() {
            while (index < text.length() && " \t\r\n".indexOf(text.charAt(index)) >= 0) { index++; }
        }
        Object value(int depth) {
            if (depth > 40) { throw invalid(); }
            space();
            if (index == text.length()) { throw invalid(); }
            char c = text.charAt(index);
            if (c == '"') { return string(); }
            if (c == '{') {
                index++;
                Map<String, Object> map = new LinkedHashMap<>();
                if (take('}')) { return map; }
                do {
                    space();
                    String key = string();
                    if (!take(':') || map.containsKey(key)) { throw invalid(); }
                    map.put(key, value(depth + 1));
                } while (take(','));
                if (!take('}')) { throw invalid(); }
                return map;
            }
            if (c == '[') {
                index++;
                List<Object> list = new ArrayList<>();
                if (take(']')) { return list; }
                do { list.add(value(depth + 1)); } while (take(','));
                if (!take(']')) { throw invalid(); }
                return list;
            }
            for (String literal : List.of("true", "false", "null")) {
                if (text.startsWith(literal, index)) {
                    index += literal.length();
                    return literal.equals("null") ? null : Boolean.valueOf(literal);
                }
            }
            int start = index;
            if (c == '-') { index++; }
            if (index >= text.length()) { throw invalid(); }
            if (text.charAt(index) == '0') { index++; }
            else {
                if (!digit19()) { throw invalid(); }
                while (digit()) { index++; }
            }
            if (index < text.length() && text.charAt(index) == '.') {
                index++;
                if (!digit()) { throw invalid(); }
                while (digit()) { index++; }
            }
            if (index < text.length() && "eE".indexOf(text.charAt(index)) >= 0) {
                index++;
                if (index < text.length() && "+-".indexOf(text.charAt(index)) >= 0) { index++; }
                if (!digit()) { throw invalid(); }
                while (digit()) { index++; }
            }
            try { return new BigDecimal(text.substring(start, index)); }
            catch (NumberFormatException e) { throw invalid(); }
        }
        private boolean digit() {
            return index < text.length() && text.charAt(index) >= '0' && text.charAt(index) <= '9';
        }
        private boolean digit19() {
            return index < text.length() && text.charAt(index) >= '1' && text.charAt(index) <= '9';
        }
        boolean take(char c) {
            space();
            if (index < text.length() && text.charAt(index) == c) { index++; return true; }
            return false;
        }
        String string() {
            if (index >= text.length() || text.charAt(index++) != '"') { throw invalid(); }
            StringBuilder result = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') {
                    String value = result.toString();
                    validUnicode(value);
                    return value;
                }
                if (c < 32) { throw invalid(); }
                if (c != '\\') { result.append(c); continue; }
                if (index == text.length()) { throw invalid(); }
                switch (text.charAt(index++)) {
                    case '"' -> result.append('"');
                    case '\\' -> result.append('\\');
                    case '/' -> result.append('/');
                    case 'b' -> result.append('\b');
                    case 'f' -> result.append('\f');
                    case 'n' -> result.append('\n');
                    case 'r' -> result.append('\r');
                    case 't' -> result.append('\t');
                    case 'u' -> {
                        if (index + 4 > text.length()) { throw invalid(); }
                        for (int i = index; i < index + 4; i++) {
                            char hex = text.charAt(i);
                            if (!((hex >= '0' && hex <= '9') || (hex >= 'a' && hex <= 'f')
                                    || (hex >= 'A' && hex <= 'F'))) { throw invalid(); }
                        }
                        try { result.append((char) Integer.parseInt(text.substring(index, index + 4), 16)); }
                        catch (NumberFormatException e) { throw invalid(); }
                        index += 4;
                    }
                    default -> throw invalid();
                }
            }
            throw invalid();
        }
    }
}
