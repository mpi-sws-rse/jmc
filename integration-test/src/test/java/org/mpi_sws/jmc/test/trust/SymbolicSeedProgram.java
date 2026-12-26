package org.mpi_sws.jmc.test.trust;

import java.util.function.Consumer;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;

/** Two threads that share a variable and evaluate conditions on symbolic integers. */
final class SymbolicSeedProgram {

    private static final class State {
        int x;
        int first;
        String second = "";
    }

    private SymbolicSeedProgram() {}

    /**
     * Runs the program once.
     *
     * @param end gets the results of the conditions, the value read, and the concrete values
     */
    static void execute(Consumer<String> end) {
        State s = new State();
        SymbolicInteger u = new SymbolicInteger("u");
        SymbolicInteger v = new SymbolicInteger("v");
        Thread a =
                new Thread(
                        () -> {
                            s.first = positive(u) ? 1 : 2;
                            s.x = s.first;
                        });
        Thread b =
                new Thread(
                        () -> {
                            boolean before = positive(v);
                            s.second = before + " " + s.x;
                        });
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        end.accept(s.first + " " + s.second + " " + u.getIntValue() + " " + v.getIntValue());
    }

    private static boolean positive(SymbolicInteger u) {
        return new SymbolicFormula().evaluate(new ArithmeticFormula().gt(u, 0));
    }
}
