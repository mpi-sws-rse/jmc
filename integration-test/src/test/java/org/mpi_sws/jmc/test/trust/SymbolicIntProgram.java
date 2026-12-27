package org.mpi_sws.jmc.test.trust;

import java.util.List;
import java.util.function.Consumer;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.symbolic.integer.AbstractInteger;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticStatement;
import org.mpi_sws.jmc.api.symbolic.integer.ConcreteInteger;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;

/** Conditions on symbolic integers, and the same conditions on Java integers. */
final class SymbolicIntProgram {

    private SymbolicIntProgram() {}

    /**
     * Runs a program in which each thread evaluates the conditions on its own two symbolic
     * integers.
     *
     * @param conditions the name of the conditions
     * @param threads the number of threads
     * @param end gets the results of each thread, a digit per condition
     */
    static void execute(String conditions, int threads, Consumer<String> end) {
        String[] results = new String[threads];
        Thread[] all = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            int me = i;
            SymbolicInteger u = new SymbolicInteger("u" + i);
            SymbolicInteger v = new SymbolicInteger("v" + i);
            all[i] = new Thread(() -> results[me] = evaluate(conditions, u, v));
        }
        for (Thread t : all) {
            t.start();
        }
        for (Thread t : all) {
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        end.accept(String.join(" ", results));
    }

    private static String evaluate(String conditions, SymbolicInteger u, SymbolicInteger v) {
        ArithmeticFormula f = new ArithmeticFormula();
        switch (conditions) {
            case "factor" -> {
                SymbolicInteger a = value("*", u, number(1000));
                return digit(f.gt(a, 5)) + digit(f.gt(u, 0)) + digit(f.lt(a, 70000));
            }
            case "quotient and remainder" -> {
                SymbolicInteger a = value("/", u, number(7));
                SymbolicInteger b = value("%", u, number(5));
                return digit(f.gt(a, 3)) + digit(f.eq(b, 2)) + digit(f.gt(u, 0));
            }
            case "successor" -> {
                return digit(f.gt(value("+", u, number(1)), u)) + digit(f.geq(u, 0));
            }
            case "opposite" -> {
                return digit(f.eq(value("-", number(0), u), u)) + digit(f.eq(u, 0));
            }
            case "negative divisor" -> {
                SymbolicInteger a = value("/", u, number(-3));
                SymbolicInteger b = value("%", u, number(-3));
                return digit(f.eq(a, 0)) + digit(f.lt(b, 0)) + digit(f.lt(u, 0));
            }
            case "limits" -> {
                SymbolicInteger a = value("/", u, number(-1));
                return digit(f.leq(a, -1))
                        + digit(f.eq(value("%", u, number(-1)), 0))
                        + digit(f.distinct(List.of(u, a)));
            }
            case "two variables" -> {
                SymbolicInteger a = value("-", u, v);
                return digit(f.gt(u, v)) + digit(f.gt(a, 0)) + digit(f.neq(u, v));
            }
            default -> throw new IllegalArgumentException(conditions);
        }
    }

    /**
     * The results of the conditions for two Java integers.
     *
     * @param conditions the name of the conditions
     * @param u the first integer
     * @param v the second integer
     * @return a digit per condition
     */
    static String inJava(String conditions, int u, int v) {
        return switch (conditions) {
            case "factor" -> digit(u * 1000 > 5) + digit(u > 0) + digit(u * 1000 < 70000);
            case "quotient and remainder" ->
                    digit(u / 7 > 3) + digit(u % 5 == 2) + digit(u > 0);
            case "successor" -> digit(u + 1 > u) + digit(u >= 0);
            case "opposite" -> digit(0 - u == u) + digit(u == 0);
            case "negative divisor" -> digit(u / -3 == 0) + digit(u % -3 < 0) + digit(u < 0);
            case "limits" -> digit(u / -1 <= -1) + digit(u % -1 == 0) + digit(u != u / -1);
            case "two variables" -> digit(u > v) + digit(u - v > 0) + digit(u != v);
            default -> throw new IllegalArgumentException(conditions);
        };
    }

    private static SymbolicInteger value(String operator, AbstractInteger a, AbstractInteger b) {
        ArithmeticStatement statement = new ArithmeticStatement();
        switch (operator) {
            case "+" -> statement.add(a, b);
            case "-" -> statement.sub(a, b);
            case "*" -> statement.mul(a, b);
            case "/" -> statement.div(a, b);
            case "%" -> statement.mod(a, b);
            default -> throw new IllegalArgumentException(operator);
        }
        SymbolicInteger result = new SymbolicInteger("result");
        result.assign(statement);
        return result;
    }

    private static ConcreteInteger number(int value) {
        return new ConcreteInteger(value);
    }

    private static String digit(JmcBooleanFormula condition) {
        return digit(new SymbolicFormula().evaluate(condition));
    }

    private static String digit(boolean result) {
        return result ? "1" : "0";
    }
}
