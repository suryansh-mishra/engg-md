package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.Objects;

/**
 * Recursive-descent parser for
 * {@code expr := term (('+'|'-') term)*}, {@code term := factor (('*'|'/') factor)*},
 * {@code factor := NUMBER | IDENT | '-' factor | '(' expr ')'}. Input length and nesting depth are bounded,
 * so hostile input cannot exhaust the stack. A parser instance is single use; {@link #parse} makes one per call.
 */
public final class ExpressionParser {
    public static final int MAX_LENGTH = 200;
    public static final int MAX_DEPTH = 50;

    private final String source;
    private int pos;
    private int depth;

    private ExpressionParser(String source) {
        this.source = source;
    }

    public static Expr parse(String source) {
        Objects.requireNonNull(source, "source");
        if (source.length() > MAX_LENGTH) {
            throw new ExpressionException("expression longer than " + MAX_LENGTH + " characters");
        }
        ExpressionParser parser = new ExpressionParser(source);
        Expr result = parser.expr();
        parser.skipSpaces();
        if (parser.pos != source.length()) {
            throw parser.error("unexpected '" + source.charAt(parser.pos) + "'");
        }
        return result;
    }

    private Expr expr() {
        Expr left = term();
        while (true) {
            skipSpaces();
            if (accept('+')) {
                left = new Expr.Binary(Expr.Op.ADD, left, term());
            } else if (accept('-')) {
                left = new Expr.Binary(Expr.Op.SUB, left, term());
            } else {
                return left;
            }
        }
    }

    private Expr term() {
        Expr left = factor();
        while (true) {
            skipSpaces();
            if (accept('*')) {
                left = new Expr.Binary(Expr.Op.MUL, left, factor());
            } else if (accept('/')) {
                left = new Expr.Binary(Expr.Op.DIV, left, factor());
            } else {
                return left;
            }
        }
    }

    private Expr factor() {
        if (++depth > MAX_DEPTH) {
            throw error("nesting deeper than " + MAX_DEPTH);
        }
        try {
            skipSpaces();
            if (pos >= source.length()) {
                throw error("unexpected end of input");
            }
            char c = source.charAt(pos);
            if (c == '(') {
                pos++;
                Expr inner = expr();
                skipSpaces();
                if (!accept(')')) {
                    throw error("expected ')'");
                }
                return inner;
            }
            if (c == '-') {
                pos++;
                return new Expr.Binary(Expr.Op.SUB, new Expr.Num(0), factor());
            }
            if (Character.isDigit(c)) {
                return number();
            }
            if (Character.isLetter(c)) {
                return variable();
            }
            throw error("unexpected '" + c + "'");
        } finally {
            depth--;
        }
    }

    private Expr number() {
        int start = pos;
        while (pos < source.length() && Character.isDigit(source.charAt(pos))) {
            pos++;
        }
        try {
            return new Expr.Num(Long.parseLong(source.substring(start, pos)));
        } catch (NumberFormatException e) {
            throw error("number out of range");
        }
    }

    private Expr variable() {
        int start = pos;
        while (pos < source.length()
                && (Character.isLetterOrDigit(source.charAt(pos)) || source.charAt(pos) == '_')) {
            pos++;
        }
        return new Expr.Var(source.substring(start, pos));
    }

    private boolean accept(char c) {
        if (pos < source.length() && source.charAt(pos) == c) {
            pos++;
            return true;
        }
        return false;
    }

    private void skipSpaces() {
        while (pos < source.length() && source.charAt(pos) == ' ') {
            pos++;
        }
    }

    private ExpressionException error(String message) {
        return new ExpressionException(message + " at position " + pos);
    }
}
