package lld.m05.mementoflyweightinterpreterandpatterncoverage;

import java.util.Map;

/** The abstract syntax of the grammar: each node knows how to interpret itself against a variable context. */
public sealed interface Expr permits Expr.Num, Expr.Var, Expr.Binary {
    long eval(Map<String, Long> variables);

    record Num(long value) implements Expr {
        @Override
        public long eval(Map<String, Long> variables) {
            return value;
        }

        @Override
        public String toString() {
            return Long.toString(value);
        }
    }

    record Var(String name) implements Expr {
        @Override
        public long eval(Map<String, Long> variables) {
            Long value = variables.get(name);
            if (value == null) {
                throw new ExpressionException("unbound variable " + name);
            }
            return value;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    enum Op {
        ADD('+'), SUB('-'), MUL('*'), DIV('/');

        final char symbol;

        Op(char symbol) {
            this.symbol = symbol;
        }

        long apply(long a, long b) {
            return switch (this) {
                case ADD -> Math.addExact(a, b);
                case SUB -> Math.subtractExact(a, b);
                case MUL -> Math.multiplyExact(a, b);
                case DIV -> b == -1 ? Math.negateExact(a) : a / b;
            };
        }
    }

    /** Overflow and division by zero surface as ArithmeticException; they are never wrapped around or replaced by 0. */
    record Binary(Op op, Expr left, Expr right) implements Expr {
        @Override
        public long eval(Map<String, Long> variables) {
            return op.apply(left.eval(variables), right.eval(variables));
        }

        @Override
        public String toString() {
            return "(" + left + " " + op.symbol + " " + right + ")";
        }
    }
}
