package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;

/**
 * Main evaluates {@code u == 42} for a symbolic integer u and starts readers and writers of one
 * atomic integer. A reader reads it and evaluates a formula over u. Without formulas, every result
 * is false.
 */
final class RevisitProgram {

    /** What the readers and writers evaluate. */
    enum Formulas {
        /** Nothing. */
        NONE,
        /** Each reader {@code u == 42}. */
        EQUAL,
        /** Reader i {@code u > 100 * i}. */
        GREATER,
        /** As {@code GREATER}, and writer i {@code u > 100 * i + 50} before it writes. */
        WRITERS_TOO
    }

    private RevisitProgram() {}

    private static boolean evaluate(JmcBooleanFormula formula) {
        return new SymbolicFormula().evaluate(formula);
    }

    /**
     * Runs the program once.
     *
     * @param writers the number of writers; writer i writes i
     * @param readers the number of readers
     * @param formulas what the readers and writers evaluate; with {@code NONE} main
     *     evaluates nothing either
     * @param outcome gets the result of main, for each reader its result and the value read, and
     *     the result of each writer
     */
    static void execute(
            int writers, int readers, Formulas formulas, Consumer<String> outcome) {
        AtomicInteger x = new AtomicInteger(0);
        SymbolicInteger u = formulas == Formulas.NONE ? null : new SymbolicInteger("u");
        boolean first = u != null && evaluate(new ArithmeticFormula().eq(u, 42));
        String[] seen = new String[readers + writers + 1];
        Thread[] threads = new Thread[readers + writers];
        for (int i = 1; i <= readers; i++) {
            int me = i;
            threads[i - 1] =
                    new Thread(
                            () -> {
                                int read = x.get();
                                boolean result = false;
                                if (formulas == Formulas.EQUAL) {
                                    result = evaluate(new ArithmeticFormula().eq(u, 42));
                                } else if (formulas != Formulas.NONE) {
                                    result = evaluate(new ArithmeticFormula().gt(u, 100 * me));
                                }
                                seen[me] = " " + result + " " + read;
                            });
        }
        for (int i = 1; i <= writers; i++) {
            int value = i;
            threads[readers + i - 1] =
                    new Thread(
                            () -> {
                                boolean result =
                                        formulas == Formulas.WRITERS_TOO
                                                && evaluate(
                                                        new ArithmeticFormula()
                                                                .gt(u, 100 * value + 50));
                                seen[readers + value] = " " + result;
                                x.set(value);
                            });
        }
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        StringBuilder all = new StringBuilder().append(first);
        for (int i = 1; i <= readers + writers; i++) {
            all.append(seen[i]);
        }
        outcome.accept(all.toString());
    }
}
