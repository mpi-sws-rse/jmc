package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymInt;

/**
 * A process that chooses between two values for ever; a subclass says which number it reads besides. The class itself
 * has no hidden input. For S5ScanTest; public, so that a class made by another loader can extend it.
 */
public class S5Loop implements StateMachine {
    /** What is done with the number: unused, matched, wrong (1 of 2), rare (1 of 64) or operation (wrong, 1 of 2). */
    protected final String use;

    /** Makes the machine that ignores its number. */
    public S5Loop() {
        this("unused");
    }

    /** Makes a machine. */
    protected S5Loop(String use) {
        this.use = use;
    }

    /** The number that the process reads in each step. */
    protected int number() {
        return 0;
    }

    @Override
    public Operation operation(State s) {
        String kind = use.equals("operation") && (number() & 1) == 1 ? "j" : "i";
        return Operation.choose(Value.of(kind, SymInt.of(0)), Value.of(kind, SymInt.of(1)));
    }

    @Override
    public State next(State s, Value answer) {
        if (use.equals("operation")) {
            return answer.kind().equals("j") ? State.of("bad", SymInt.of(0)) : s;
        }
        int n = number();
        if (use.equals("matched")) {
            return State.of("p", SymInt.of(n & 1));
        }
        boolean bad = use.equals("wrong") && (n & 1) == 1 || use.equals("rare") && (n & 63) == 63;
        return bad ? State.of("bad", SymInt.of(0)) : s;
    }
}
