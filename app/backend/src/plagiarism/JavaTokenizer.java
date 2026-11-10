package plagiarism;

import java.util.*;

// AI-generated (Claude Code): normalises Java source into tokens that survive renaming and reformatting.
/**
 * Splits Java source into tokens that ignore cosmetic changes.
 *
 * <p>Comments and whitespace are dropped, every identifier becomes {@code ID} and every
 * literal becomes {@code LIT}, so renaming variables, rewording comments or changing
 * printed text does not change the token stream. {@code package} and {@code import}
 * statements are dropped because every student writes the same ones.
 */
public final class JavaTokenizer {

    /** Normalised token kind and its 1-based source line for highlighting matches. */
    public record Token(String kind, int line) {
    }

    static final String IDENTIFIER = "ID";
    static final String LITERAL = "LIT";

    private static final Set<String> KEYWORDS = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "var", "record", "yield");

    private static final Set<String> LITERAL_WORDS = Set.of("true", "false", "null");

    /** Longest first, so {@code >>>=} is not read as {@code >>} then {@code >=}. */
    private static final String[] OPERATORS = {
            ">>>=", "<<=", ">>=", ">>>", "...", "->", "::", "++", "--", "&&", "||", "==", "!=", "<=", ">=",
            "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "<<", ">>"};

    private static final String TEXT_BLOCK_QUOTE = "\"\"\"";

    // AI-generated (Claude Code): lexes the source and drops package and import statements.
    public List<Token> tokenize(String source) {
        return withoutImports(new Lexer(source).readAll());
    }

    // AI-generated (Claude Code): keeps keywords, maps true/false/null to LIT and every other word to ID.
    private static String kindOf(String word) {
        if (KEYWORDS.contains(word)) {
            return word;
        }
        return LITERAL_WORDS.contains(word) ? LITERAL : IDENTIFIER;
    }

    // AI-generated (Claude Code): skips tokens from each import/package keyword up to its semicolon.
    /** Drops every {@code import ...;} and {@code package ...;} statement. */
    private static List<Token> withoutImports(List<Token> tokens) {
        List<Token> kept = new ArrayList<>(tokens.size());
        boolean inImport = false;
        for (Token token : tokens) {
            if (inImport) {
                inImport = !token.kind().equals(";");
            } else if (token.kind().equals("import") || token.kind().equals("package")) {
                inImport = true;
            } else {
                kept.add(token);
            }
        }
        return kept;
    }

    // AI-generated (Claude Code): single-pass lexer that tracks line numbers for highlighting.
    /** Reads the source once from start to end, keeping track of the current line. */
    private static final class Lexer {
        private final String source;
        private final List<Token> tokens = new ArrayList<>();
        private int pos;
        private int line = 1;

        Lexer(String source) {
            this.source = source;
        }

        // AI-generated (Claude Code): skips whitespace and comments and emits literal, word and operator
        // tokens.
        List<Token> readAll() {
            while (pos < source.length()) {
                char c = source.charAt(pos);
                if (Character.isWhitespace(c) || c == '﻿') {
                    moveTo(pos + 1);
                } else if (source.startsWith("//", pos)) {
                    moveTo(endOfLine());
                } else if (source.startsWith("/*", pos)) {
                    moveTo(endOfBlockComment());
                } else if (source.startsWith(TEXT_BLOCK_QUOTE, pos)) {
                    add(LITERAL, endOfQuoted(pos + 3, TEXT_BLOCK_QUOTE));
                } else if (c == '"' || c == '\'') {
                    add(LITERAL, endOfQuoted(pos + 1, String.valueOf(c)));
                } else if (startsNumber()) {
                    add(LITERAL, endOfNumber());
                } else if (Character.isJavaIdentifierStart(c)) {
                    int end = endOfWord();
                    add(kindOf(source.substring(pos, end)), end);
                } else {
                    String operator = operatorHere();
                    add(operator, pos + operator.length());
                }
            }
            return tokens;
        }

        /** Records the token from here to {@code end} and moves past it. */
        private void add(String kind, int end) {
            tokens.add(new Token(kind, line));
            moveTo(end);
        }

        /** Moves forward to {@code end}, counting the line breaks passed. */
        private void moveTo(int end) {
            for (; pos < end; pos++) {
                if (source.charAt(pos) == '\n') { line++; }
            }
        }

        private int endOfLine() {
            int newline = source.indexOf('\n', pos);
            return newline < 0 ? source.length() : newline;
        }

        private int endOfBlockComment() {
            int close = source.indexOf("*/", pos + 2);
            return close < 0 ? source.length() : close + 2;
        }

        // AI-generated (Claude Code): finds the closing quote, skipping escapes; unclosed literals stop at
        // the line end.
        /**
         * Index just past the closing quote, skipping backslash escapes. An unclosed string or
         * char literal stops at the end of its line.
         */
        private int endOfQuoted(int from, String quote) {
            boolean textBlock = quote.equals(TEXT_BLOCK_QUOTE);
            int i = from;
            while (i < source.length()) {
                char c = source.charAt(i);
                if (c == '\\') {
                    i += 2;
                } else if (source.startsWith(quote, i)) {
                    return i + quote.length();
                } else if (c == '\n' && !textBlock) {
                    return i;
                } else {
                    i++;
                }
            }
            return source.length();
        }

        private boolean startsNumber() {
            char c = source.charAt(pos);
            return Character.isDigit(c)
                    || (c == '.' && pos + 1 < source.length() && Character.isDigit(source.charAt(pos + 1)));
        }

        // AI-generated (Claude Code): scans decimal, hex, underscore, suffix and exponent number forms.
        /** Covers forms like {@code 42}, {@code 0x1F}, {@code 1_000L}, {@code 3.5e-2} and {@code 0x1p+3}. */
        private int endOfNumber() {
            boolean hex = source.startsWith("0x", pos) || source.startsWith("0X", pos);
            String exponentLetters = hex ? "pP" : "eE";
            int i = pos + 1;
            while (i < source.length()) {
                char c = source.charAt(i);
                boolean exponentSign = (c == '+' || c == '-') && exponentLetters.indexOf(source.charAt(i - 1)) >= 0;
                if (!(Character.isLetterOrDigit(c) || c == '_' || c == '.' || exponentSign)) {
                    break;
                }
                i++;
            }
            return i;
        }

        private int endOfWord() {
            int i = pos + 1;
            while (i < source.length() && Character.isJavaIdentifierPart(source.charAt(i))) { i++; }
            return i;
        }

        // AI-generated (Claude Code): matches the longest operator first so >>>= stays one token.
        private String operatorHere() {
            for (String operator : OPERATORS) {
                if (source.startsWith(operator, pos)) { return operator; }
            }
            return String.valueOf(source.charAt(pos));
        }
    }
}
