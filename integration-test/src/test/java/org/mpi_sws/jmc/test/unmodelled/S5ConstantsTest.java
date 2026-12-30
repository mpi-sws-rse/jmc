package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.ObligationRunner;
import org.mpi_sws.jmc.mp.obligation.Operation;
import org.mpi_sws.jmc.mp.obligation.Report;
import org.mpi_sws.jmc.mp.obligation.State;
import org.mpi_sws.jmc.mp.obligation.StateMachine;
import org.mpi_sws.jmc.mp.obligation.StateMachineProgram;
import org.mpi_sws.jmc.mp.obligation.Template;
import org.mpi_sws.jmc.mp.obligation.Value;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.test.mp.RefusedAtFirstUse;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/**
 * Transitions that read fields, in code that the agent has rewritten: a constant is no input of a process, a field that
 * can change is one (plan/ind/cav/S5-TESTS.md 14, CF). This class is rewritten too: outside a check it reads no field.
 */
class S5ConstantsTest {
    enum Plain {
        ONE, TWO
    }

    enum Counting {
        ONE;
        int count;
    }

    static final class Cell {
        int value;
    }

    static final class Holder {
        final Cell cell = new Cell();
    }

    static final class Fields {
        static final int NUMBER = Integer.parseInt("3");
        static final String TEXT = String.valueOf(3);
        static final int[] ARRAY = {3};
        static int variable = 3;
    }

    static final class Lists {
        static final List<Integer> LIST = new ArrayList<>();
    }

    static final class Atomic {
        static final AtomicInteger ATOMIC = new AtomicInteger(3);
    }

    // Each source is a class of its own: the scan takes all lambdas of a class with the same interface together.

    static final class Number implements IntSupplier {
        @Override
        public int getAsInt() {
            return Fields.NUMBER;
        }
    }

    static final class Text implements IntSupplier {
        @Override
        public int getAsInt() {
            return Fields.TEXT.length();
        }
    }

    static final class EnumConstant implements IntSupplier {
        @Override
        public int getAsInt() {
            return Plain.TWO == null ? 1 : 0;
        }
    }

    static final class EnumSwitch implements IntSupplier {
        @Override
        public int getAsInt() {
            return bySwitch(Plain.ONE);
        }

        private static int bySwitch(Plain p) {
            switch (p) {
                case ONE:
                    return 1;
                default:
                    return 2;
            }
        }
    }

    static final class Variable implements IntSupplier {
        @Override
        public int getAsInt() {
            return Fields.variable;
        }
    }

    static final class Write implements IntSupplier {
        @Override
        public int getAsInt() {
            return Fields.variable = 4;
        }
    }

    static final class OfArray implements IntSupplier {
        @Override
        public int getAsInt() {
            return Fields.ARRAY[0];
        }
    }

    static final class OfList implements IntSupplier {
        @Override
        public int getAsInt() {
            return Lists.LIST.size();
        }
    }

    static final class OfAtomic implements IntSupplier {
        @Override
        public int getAsInt() {
            return Atomic.ATOMIC.get();
        }
    }

    static final class CountOf implements IntSupplier {
        @Override
        public int getAsInt() {
            return Counting.ONE.count;
        }
    }

    static final class CountingConstant implements IntSupplier {
        @Override
        public int getAsInt() {
            return Counting.ONE == null ? 1 : 0;
        }
    }

    static final class Zero implements IntSupplier {
        @Override
        public int getAsInt() {
            return 0;
        }
    }

    record CellOf(Holder h) implements IntSupplier {
        @Override
        public int getAsInt() {
            return h.cell == null ? 1 : 0;
        }
    }

    record ValueOf(Holder h) implements IntSupplier {
        @Override
        public int getAsInt() {
            return h.cell.value;
        }
    }

    private static Report run(StateMachine machine) {
        StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("p"), machine).build();
        return new ObligationRunner(p, 1, List.of(Template.named("a").state("P", State.of("p")).build())).run();
    }

    /** Stays in p, whatever the number is, so that the candidate itself is right. */
    private static Report reading(IntSupplier source) {
        return run(new StateMachine() {
            @Override
            public Operation operation(State s) {
                return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
            }

            @Override
            public State next(State s, Value answer) {
                return source.getAsInt() == -1 ? State.of("bad") : s;
            }
        });
    }

    /**
     * The first use of a class runs its initialiser inside the transition, which is refused as an event. Only recorded
     * here, and never a proof that is not one; what is tested are the runs after it.
     */
    private static void firstUse(String what, IntSupplier source) {
        Report r = reading(source);
        String text = r.toString();
        System.out.println("S5 RATE CF first use, " + what + ": " + r.answer().name()
                + (text.contains("STATIC_INIT") ? " (static initialiser)" : ""));
    }

    private static void constant(String what, IntSupplier source) {
        firstUse(what, source);
        for (int i = 1; i <= 3; i++) {
            Report r = reading(source);
            assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", r.answer().name(), what + ", run " + i + ": " + r);
            assertTrue(r.toString().contains("assuming"));
        }
    }

    private static void refused(String what, String field, IntSupplier source) {
        firstUse(what, source);
        for (int i = 1; i <= 3; i++) {
            Report r = reading(source);
            assertEquals("UNSUPPORTED", r.answer().name(), what + ", run " + i + ": " + r);
            assertTrue(r.toString().contains(field), what + ", run " + i + ": " + r);
        }
    }

    /** A stated limit: the agent takes "final" from the static fields of a class that it rewrites. */
    private static void limit(String what, String field, IntSupplier source) {
        refused(what, field, source);
        String text = reading(source).toString();
        System.out.println("S5 TEXT " + what + ": " + text);
        assertTrue(text.contains("JmcIgnoreInstrumentation"), what + ": " + text);
        assertTrue(text.contains("state machine"), what + ": " + text);
    }

    @Test
    @RefusedAtFirstUse("Fields")
    void cf2_finalNumber() {
        limit("final int", "NUMBER", new Number());
    }

    @Test
    @RefusedAtFirstUse("Fields")
    void cf2_finalText() {
        limit("final String", "TEXT", new Text());
    }

    @Test
    void cf2_enumConstant() {
        constant("enum constant", new EnumConstant());
    }

    /** The table of the switch is in a class that the compiler makes, so the advice has to be another one. */
    @Test
    @RefusedAtFirstUse
    void cf2_enumSwitch() {
        IntSupplier source = new EnumSwitch();
        refused("switch", "", source);
        String text = reading(source).toString();
        System.out.println("S5 TEXT switch: " + text);
        assertTrue(text.contains("switch"), text);
        assertTrue(text.matches("(?s).*\\bif\\b.*") || text.contains("without the agent"), text);
    }

    @Test
    @RefusedAtFirstUse("Fields")
    void cf3_variable() {
        limit("static int", "variable", new Variable());
        refused("write", "variable", new Write());
    }

    @Test
    void cf4_finalButItsObjectChanges() {
        refused("array", "", new OfArray());
        refused("list", "", new OfList());
        refused("atomic", "", new OfAtomic());
    }

    @Test
    void cf5_enumWithAVariable() {
        refused("enum with a variable", "", new CountOf());
        refused("enum with a variable, only its constant", "ONE", new CountingConstant());
    }

    @Test
    void cf6_throughAFinalField() {
        refused("cell", "cell", new CellOf(new Holder()));
        refused("value of the cell", "", new ValueOf(new Holder()));
    }

    /** The class of the machine reads its own final array: no event. The candidate is wrong from call 5 on. */
    @Test
    void cf7_ownFinalArray() {
        Report r = run(new StateMachine() {
            private final int[] calls = new int[1];

            @Override
            public Operation operation(State s) {
                return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
            }

            @Override
            public State next(State s, Value answer) {
                return ++calls[0] >= 5 ? State.of("bad") : s;
            }
        });
        for (String line : r.toString().split("\\R")) {
            assertTrue(!line.contains("PROVED") || line.contains("assuming"), line);
        }
        System.out.println("S5 RATE CF7 own final array: " + r.answer().name());
    }

    /** A program that reads no field, after another run has loaded a class with static fields. */
    @Test
    void cf8_cleanProgramAfterAnotherOne() {
        assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", reading(new Zero()).answer().name());
        reading(new Number());
        for (int i = 1; i <= 3; i++) {
            Report r = reading(new Zero());
            assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", r.answer().name(), "run " + i + ": " + r);
        }
    }
}
