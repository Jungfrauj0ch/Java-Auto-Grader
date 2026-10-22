package ui.web;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Minimal JSON for the web API: a writer for response values and a strict parser for request bodies.
 *
 * <p>The writer accepts {@code null}, strings, booleans, numbers, enums (their name), dates and
 * instants ({@code toString()}), maps, iterables, {@link Optional} and {@link Obj}. Non-finite
 * doubles become {@code null}, so a missing statistic is never reported as a number. Characters
 * that could end an HTML script block ({@code < > &}) and the JavaScript line separators are
 * escaped as well, so output is safe to embed. Anything else (notably {@link Path}, which is an
 * {@code Iterable}) is rejected so internal objects cannot leak by accident.
 *
 * <p>The parser follows RFC 8259 strictly (no comments, trailing commas, single quotes, leading
 * zeros or duplicate keys), rejects strings holding unpaired surrogates, and enforces input-size
 * and nesting limits. Objects become
 * insertion-ordered maps, arrays lists, integers {@link Long} and other numbers {@link Double}.
 */
final class Json {

    /** Deepest nesting the parser accepts. */
    static final int MAX_DEPTH = 32;
    /** Longest input, in characters, the parser accepts. */
    static final int MAX_CHARS = 64 * 1024;
    private static final int MAX_WRITE_DEPTH = 64;
    private static final int MAX_NUMBER_CHARS = 64;
    /** JavaScript treats these as line breaks inside string literals, so they are always escaped. */
    private static final char LINE_SEPARATOR = (char) 0x2028;
    private static final char PARAGRAPH_SEPARATOR = (char) 0x2029;

    private Json() {
    }

    /** An insertion-ordered JSON object under construction. */
    static final class Obj {
        private final Map<String, Object> fields = new LinkedHashMap<>();

        Obj put(String name, Object value) {
            fields.put(name, value);
            return this;
        }

        Map<String, Object> fields() {
            return Collections.unmodifiableMap(fields);
        }
    }

    static Obj obj() {
        return new Obj();
    }

    // ------------------------------------------------------------------ writer

    static String write(Object value) {
        StringBuilder out = new StringBuilder(256);
        append(out, value, 0);
        return out.toString();
    }

    private static void append(StringBuilder out, Object value, int depth) {
        if (depth > MAX_WRITE_DEPTH) {
            throw new IllegalArgumentException("JSON value nested too deeply");
        }
        if (value == null) {
            out.append("null");
        } else if (value instanceof CharSequence text) {
            quote(out, text.toString());
        } else if (value instanceof Boolean flag) {
            out.append(flag.booleanValue());
        } else if (value instanceof Number number) {
            out.append(number(number));
        } else if (value instanceof Enum<?> constant) {
            quote(out, constant.name());
        } else if (value instanceof TemporalAccessor time) {
            quote(out, time.toString());
        } else if (value instanceof Obj object) {
            appendMap(out, object.fields, depth);
        } else if (value instanceof Map<?, ?> map) {
            appendMap(out, map, depth);
        } else if (value instanceof Optional<?> optional) {
            append(out, optional.orElse(null), depth);
        } else if (value instanceof Path) {
            throw new IllegalArgumentException("Paths are not serialised; convert deliberately");
        } else if (value instanceof Iterable<?> items) {
            out.append('[');
            boolean first = true;
            for (Object item : items) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                append(out, item, depth + 1);
            }
            out.append(']');
        } else if (value instanceof Object[] items) {
            append(out, List.of(items), depth);
        } else {
            throw new IllegalArgumentException("Unsupported JSON value type: " + value.getClass().getName());
        }
    }

    private static void appendMap(StringBuilder out, Map<?, ?> map, int depth) {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            quote(out, String.valueOf(entry.getKey()));
            out.append(':');
            append(out, entry.getValue(), depth + 1);
        }
        out.append('}');
    }

    /** JSON text for a number; NaN and infinities become {@code null}. */
    static String number(Number number) {
        if (number instanceof Double || number instanceof Float) {
            return number(number.doubleValue());
        }
        if (number instanceof Integer || number instanceof Long || number instanceof Short
                || number instanceof Byte || number instanceof BigInteger) {
            return number.toString();
        }
        if (number instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        return number(number.doubleValue());
    }

    static String number(double value) {
        if (!Double.isFinite(value)) {
            return "null";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2);
        quote(out, text);
        return out.toString();
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7f || c == '<' || c == '>' || c == '&' || c == LINE_SEPARATOR
                            || c == PARAGRAPH_SEPARATOR || isLoneSurrogate(text, i)) {
                        unicode(out, c);
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static boolean isLoneSurrogate(String text, int i) {
        char c = text.charAt(i);
        if (Character.isHighSurrogate(c)) {
            return i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1));
        }
        if (Character.isLowSurrogate(c)) {
            return i == 0 || !Character.isHighSurrogate(text.charAt(i - 1));
        }
        return false;
    }

    private static void unicode(StringBuilder out, char c) {
        String hex = Integer.toHexString(c);
        out.append("\\u");
        for (int pad = hex.length(); pad < 4; pad++) {
            out.append('0');
        }
        out.append(hex);
    }

    // ------------------------------------------------------------------ parser

    /** Parses one JSON value; throws {@link IllegalArgumentException} describing the first problem. */
    static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("No JSON text");
        }
        if (text.length() > MAX_CHARS) {
            throw new IllegalArgumentException("JSON text is too long");
        }
        Parser parser = new Parser(text);
        parser.skipWhitespace();
        Object value = parser.value(0);
        parser.skipWhitespace();
        if (parser.pos != text.length()) {
            throw parser.error("unexpected text after the JSON value");
        }
        return value;
    }

    /** Parses text that must be a JSON object. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> parseObject(String text) {
        Object value = parse(text);
        if (!(value instanceof Map)) {
            throw new IllegalArgumentException("Expected a JSON object");
        }
        return (Map<String, Object>) value;
    }

    /** Parses an object whose values are all strings, such as a sign-in body. */
    static Map<String, String> parseFlatObject(String text) {
        Map<String, String> flat = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : parseObject(text).entrySet()) {
            if (!(entry.getValue() instanceof String value)) {
                throw new IllegalArgumentException("Field '" + entry.getKey() + "' must be a string");
            }
            flat.put(entry.getKey(), value);
        }
        return flat;
    }

    private static final class Parser {
        private final String text;
        private int pos;

        Parser(String text) {
            this.text = text;
        }

        Object value(int depth) {
            if (pos >= text.length()) {
                throw error("unexpected end of input");
            }
            char c = text.charAt(pos);
            switch (c) {
                case '{':
                    return object(depth + 1);
                case '[':
                    return array(depth + 1);
                case '"':
                    return string();
                case 't':
                    literal("true");
                    return Boolean.TRUE;
                case 'f':
                    literal("false");
                    return Boolean.FALSE;
                case 'n':
                    literal("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return number();
                    }
                    throw error("unexpected character");
            }
        }

        private Map<String, Object> object(int depth) {
            checkDepth(depth);
            pos++; // '{'
            Map<String, Object> members = new LinkedHashMap<>();
            skipWhitespace();
            if (peek() == '}') {
                pos++;
                return members;
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') {
                    throw error("expected a quoted member name");
                }
                String name = string();
                if (members.containsKey(name)) {
                    throw error("duplicate member name");
                }
                skipWhitespace();
                expect(':');
                skipWhitespace();
                members.put(name, value(depth));
                skipWhitespace();
                char next = peek();
                pos++;
                if (next == '}') {
                    return members;
                }
                if (next != ',') {
                    pos--;
                    throw error("expected ',' or '}'");
                }
            }
        }

        private List<Object> array(int depth) {
            checkDepth(depth);
            pos++; // '['
            List<Object> items = new ArrayList<>();
            skipWhitespace();
            if (peek() == ']') {
                pos++;
                return items;
            }
            while (true) {
                skipWhitespace();
                items.add(value(depth));
                skipWhitespace();
                char next = peek();
                pos++;
                if (next == ']') {
                    return items;
                }
                if (next != ',') {
                    pos--;
                    throw error("expected ',' or ']'");
                }
            }
        }

        private String string() {
            pos++; // opening quote
            StringBuilder out = new StringBuilder();
            while (true) {
                if (pos >= text.length()) {
                    throw error("unterminated string");
                }
                char c = text.charAt(pos++);
                if (c == '"') {
                    String value = out.toString();
                    for (int i = 0; i < value.length(); i++) {
                        if (isLoneSurrogate(value, i)) {
                            pos--;
                            throw error("unpaired surrogate in string");
                        }
                    }
                    return value;
                }
                if (c < 0x20) {
                    pos--;
                    throw error("control character in string");
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (pos >= text.length()) {
                    throw error("unterminated escape");
                }
                char escape = text.charAt(pos++);
                switch (escape) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> out.append(hex4());
                    default -> {
                        pos--;
                        throw error("invalid escape");
                    }
                }
            }
        }

        private char hex4() {
            if (pos + 4 > text.length()) {
                throw error("incomplete unicode escape");
            }
            int value = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(text.charAt(pos + i), 16);
                if (digit < 0) {
                    throw error("invalid unicode escape");
                }
                value = value * 16 + digit;
            }
            pos += 4;
            return (char) value;
        }

        private Object number() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            if (peek() == '0') {
                pos++;
                if (isDigit(peek())) {
                    throw error("leading zeros are not allowed");
                }
            } else if (isDigit(peek())) {
                while (isDigit(peek())) {
                    pos++;
                }
            } else {
                throw error("invalid number");
            }
            boolean integral = true;
            if (peek() == '.') {
                integral = false;
                pos++;
                if (!isDigit(peek())) {
                    throw error("digits expected after the decimal point");
                }
                while (isDigit(peek())) {
                    pos++;
                }
            }
            if (peek() == 'e' || peek() == 'E') {
                integral = false;
                pos++;
                if (peek() == '+' || peek() == '-') {
                    pos++;
                }
                if (!isDigit(peek())) {
                    throw error("digits expected in the exponent");
                }
                while (isDigit(peek())) {
                    pos++;
                }
            }
            String literal = text.substring(start, pos);
            if (literal.length() > MAX_NUMBER_CHARS) {
                throw error("number is too long");
            }
            if (integral) {
                try {
                    return Long.parseLong(literal);
                } catch (NumberFormatException tooBig) {
                    // fall through to a double
                }
            }
            double value = Double.parseDouble(literal);
            if (!Double.isFinite(value)) {
                throw error("number is out of range");
            }
            return value;
        }

        private void literal(String word) {
            if (!text.startsWith(word, pos)) {
                throw error("unexpected character");
            }
            pos += word.length();
        }

        private void expect(char c) {
            if (peek() != c) {
                throw error("expected '" + c + "'");
            }
            pos++;
        }

        private void checkDepth(int depth) {
            if (depth > MAX_DEPTH) {
                throw error("nested too deeply");
            }
        }

        void skipWhitespace() {
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        private char peek() {
            return pos < text.length() ? text.charAt(pos) : '\0';
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        IllegalArgumentException error(String problem) {
            return new IllegalArgumentException("Malformed JSON at character " + (pos + 1) + ": " + problem);
        }
    }
}
