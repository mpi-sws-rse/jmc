package org.mpi_sws.jmc.test.trust;

import java.util.function.Consumer;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;

/** A comparison of a number with a symbolic integer, the number on the left. */
final class NumberFirstProgram {

    private NumberFirstProgram() {}

    /**
     * Runs a thread that evaluates {@code 5 operator u} and then where {@code u} lies.
     *
     * @param operator the comparison
     * @param end gets the result of the comparison, and whether {@code u} is below, at or above 5
     */
    static void execute(String operator, Consumer<String> end) {
        String[] result = new String[1];
        SymbolicInteger u = new SymbolicInteger("u");
        Thread t =
                new Thread(
                        () -> {
                            ArithmeticFormula f = new ArithmeticFormula();
                            boolean holds = evaluate(compare(f, operator, u));
                            String place =
                                    evaluate(f.eq(u, 5))
                                            ? "at"
                                            : evaluate(f.lt(u, 5)) ? "below" : "above";
                            result[0] = place + " " + holds;
                        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        end.accept(result[0]);
    }

    private static JmcBooleanFormula compare(
            ArithmeticFormula f, String operator, SymbolicInteger u) {
        return switch (operator) {
            case ">=" -> f.geq(5, u);
            case ">" -> f.gt(5, u);
            case "<=" -> f.leq(5, u);
            case "<" -> f.lt(5, u);
            case "==" -> f.eq(5, u);
            case "!=" -> f.neq(5, u);
            default -> throw new IllegalArgumentException(operator);
        };
    }

    private static boolean evaluate(JmcBooleanFormula condition) {
        return new SymbolicFormula().evaluate(condition);
    }
}
