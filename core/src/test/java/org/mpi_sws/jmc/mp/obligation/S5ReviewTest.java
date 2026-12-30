package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.solver.ProverState;

/** The programs of the findings F1 and F4 to F8 of the code review: S5-TESTS.md 21. */
class S5ReviewTest {

    private static final Operation COIN = Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));

    private static Map<String, Integer> rate(String what, int runs, StateMachine m, State start, Template t) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < runs; i++) {
            Report r = new ObligationRunner(StateMachineProgram.builder().process("P", start, m).build(), 1,
                    List.of(t)).run();
            n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
            if (i == 0) {
                System.out.println("S5 TEXT review, " + what + ": " + r.toString().replace('\n', ' '));
            }
        }
        System.out.println("S5 RATE review, " + what + " runs=" + runs + ": " + n);
        return n;
    }

    private static void refused(String what, StateMachine m, State start, Template t) {
        assertEquals(Map.of("UNSUPPORTED", 40), rate(what, 40, m, start, t), what);
    }

    private static Template at(State s) {
        return Template.named("a").state("P", s).build();
    }

    // ---------------------------------------------------------------- F1: the program of the finding

    private abstract static class Idle implements StateMachine {
        protected final State idle = State.of("idle");

        abstract boolean isIdle(State s);

        @Override
        public Operation operation(State s) {
            return COIN;
        }

        @Override
        public State next(State s, Value answer) {
            if (isIdle(s)) {
                throw new AssertionError("s5");
            }
            return idle;
        }
    }

    private static final class ByReference extends Idle {
        @Override
        boolean isIdle(State s) {
            return s == idle;
        }
    }

    private static final class ByControl extends Idle {
        @Override
        boolean isIdle(State s) {
            return s.control() == "idle";
        }
    }

    private static final class ByEquals extends Idle {
        @Override
        boolean isIdle(State s) {
            return s.equals(idle);
        }
    }

    private static final class ByList extends Idle {
        @Override
        boolean isIdle(State s) {
            return List.of(idle).contains(s);
        }
    }

    @Test
    void f1_theProgramOfTheFinding() {
        refused("s == idle", new ByReference(), State.of("idle"), at(State.of("idle")));
    }

    @Test
    void f1_theControlPoint() {
        refused("s.control() == literal", new ByControl(), State.of(new String("idle")),
                at(State.of(new String("idle"))));
    }

    /** The same by value: a visible comparison of the structure is refused; through a list the check sees the failure. */
    @Test
    void f1_byValue() {
        refused("s.equals(idle)", new ByEquals(), State.of("idle"), at(State.of("idle")));
        assertEquals(Map.of("FAILED after runs", 10),
                rate("contains", 10, new ByList(), State.of("idle"), at(State.of("idle"))));
    }

    // ---------------------------------------------------------------- F4: the texts

    /** No line may end with the bare word; a line is also what ends before a separator of the report. */
    private static void noBareWord(String what, String text) {
        if (text == null) {
            return;
        }
        for (String line : text.split("\\R")) {
            assertFalse(line.strip().endsWith("PROVED"), what + ": " + line);
        }
    }

    @Test
    void f4_noBareWord() {
        for (Answer a : Answer.values()) {
            noBareWord("name", a.name());
            noBareWord("toString", a.toString());
        }
        Report r = S5ScanTest.run(new S5Loop(), 1);
        assertTrue(r.toString().contains("assuming"), r.toString());
        noBareWord("report", r.toString());
        noBareWord("assumption", r.assumption());
        noBareWord("answer", "" + r.answer());
        noBareWord("initial", "" + r.initial());
        noBareWord("results", "" + r.results());
        noBareWord("empty templates", "" + r.emptyTemplates());
        for (Result x : r.results()) {
            noBareWord("result", x.toString());
            noBareWord("reason", x.reason());
            noBareWord("assumption", x.assumption());
            noBareWord("answer", "" + x.answer());
            noBareWord("counterexample", "" + x.counterexample());
        }
        List<Runnable> wrong = List.of(() -> r.result("none", 1), () -> r.result("a", 7), () -> r.result("a"),
                () -> new ObligationRunner(StateMachineProgram.builder().build(), 1, List.of()).run(),
                () -> new ObligationRunner(StateMachineProgram.builder().process("P", State.of("p"), new S5Loop())
                        .build(), 0, List.of(at(State.of("p")))).run(),
                () -> Template.named(""), () -> State.of(""));
        for (Runnable w : wrong) {
            try {
                w.run();
            } catch (RuntimeException e) {
                noBareWord("exception", e.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- F5: an event without a text

    private static final class NoText {
        @Override
        public String toString() {
            throw new IllegalStateException("s5 no text");
        }
    }

    private static final class Raises extends S5Loop {
        private final boolean swallow;

        Raises(boolean swallow) {
            this.swallow = swallow;
        }

        @Override
        protected int number() {
            JmcRuntimeEvent e = new JmcRuntimeEvent(JmcRuntimeEvent.Type.WRITE_EVENT, JmcRuntime.currentTask());
            e.setParam("owner", new NoText());
            e.setParam("name", new NoText());
            try {
                JmcRuntime.updateEvent(e);
            } catch (RuntimeException x) {
                if (!swallow) {
                    throw x;
                }
            }
            return 0;
        }
    }

    @Test
    void f5_eventWithoutAText() {
        for (boolean swallow : new boolean[] {false, true}) {
            Map<String, Integer> n = rate("event without a text, swallowed " + swallow, 10, new Raises(swallow),
                    State.of("p", SymInt.of(0)), at(State.of("p", SymInt.variable("x"))));
            assertTrue(n.equals(Map.of("UNSUPPORTED", 10)) || n.equals(Map.of("UNSUPPORTED after runs", 10)), "" + n);
        }
        // Without the scan, which refuses the call before a run: the event itself must be seen.
        for (boolean swallow : new boolean[] {false, true}) {
            for (int i = 0; i < 10; i++) {
                ObligationRunner o = new ObligationRunner(StateMachineProgram.builder().process("P",
                        State.of("p", SymInt.of(0)), new Raises(swallow)).build(), 1,
                        List.of(at(State.of("p", SymInt.variable("x")))));
                o.scanCode = false;
                Report r = o.run();
                assertEquals(Answer.UNSUPPORTED, r.answer(), "without the scan, swallowed " + swallow + ": " + r);
                assertTrue(r.programs() > 0, r.toString());
            }
        }
    }

    // ---------------------------------------------------------------- F6: finally hides an error

    private static final class Changed {
        static int n;
    }

    private static final class FailsAndChanges {
        static int x = change();

        private static int change() {
            Changed.n = 1;
            throw new IllegalStateException("s5");
        }
    }

    private static final class HiddenByFinally extends S5Loop {
        HiddenByFinally() {
            super("wrong");
        }

        @Override
        @SuppressWarnings("finally")
        protected int number() {
            int before = Changed.n;
            try {
                before += FailsAndChanges.x;
            } finally {
                return before;
            }
        }
    }

    @Test
    void f6_finallyHidesTheError() {
        Map<String, Integer> n = new TreeMap<>();
        Report first = S5ScanTest.run(new HiddenByFinally(), 1);
        System.out.println("S5 TEXT review, finally: " + first.toString().replace('\n', ' '));
        n.merge(first.answer().name(), 1, Integer::sum);
        System.out.println("S5 RATE review, finally hides the error of an initialiser: " + n);
        assertTrue(first.answer() == Answer.UNSUPPORTED && first.programs() == 0
                || first.answer() != Answer.INTERNAL_ERROR && Answer.ASSUMPTION.matches("(?s).*(finally|initialis).*"),
                first.toString());
    }

    // ---------------------------------------------------------------- F7: a hashed collection from JMC

    private static final class Key { }

    private abstract static class FirstOfAMap extends S5Loop {
        FirstOfAMap() {
            super("wrong");
        }

        abstract Map<?, ?> map();

        @Override
        @SuppressWarnings({"unchecked", "rawtypes"})
        protected int number() {
            Map m = map();
            m.put(new Key(), 0);
            m.put(new Key(), 1);
            for (Object v : m.values()) {
                return (Integer) v;
            }
            return 7;
        }
    }

    private static final class FromAMethod extends FirstOfAMap {
        @Override
        Map<?, ?> map() {
            return new JmcRuntimeEvent(JmcRuntimeEvent.Type.HALT_EVENT, 1L).getParams();
        }
    }

    private static final class FromAField extends FirstOfAMap {
        @Override
        Map<?, ?> map() {
            return new ProverState(null).symIntVariableMap;
        }
    }

    @Test
    void f7a_mapOfAMethodOfJmc() {
        refused("map of a method of JMC", new FromAMethod(), State.of("p", SymInt.of(0)),
                at(State.of("p", SymInt.variable("x"))));
    }

    @Test
    void f7b_mapOfAFieldOfJmc() {
        refused("map of a field of JMC", new FromAField(), State.of("p", SymInt.of(0)),
                at(State.of("p", SymInt.variable("x"))));
    }

    // ---------------------------------------------------------------- F8: a variable with the name of a parameter

    private static final class MakesAVariable implements StateMachine {
        private final String name;

        MakesAVariable(String name) {
            this.name = name;
        }

        @Override
        public Operation operation(State s) {
            return COIN;
        }

        @Override
        public State next(State s, Value answer) {
            return State.of("p", SymInt.variable(name));
        }
    }

    @Test
    void f8_theNameOfAParameter() {
        SymInt x = SymInt.variable("x");
        Template zero = Template.named("a").state("P", State.of("p", x)).where(x.eq(0)).build();
        List<String> wrong = new ArrayList<>();
        for (String name : List.of("T0.x", "x", "T1.x", "a.x", "P.x", "y")) {
            Map<String, Integer> n = rate("variable " + name, 10, new MakesAVariable(name), State.of("p", SymInt.of(0)),
                    zero);
            if (!n.equals(Map.of("UNSUPPORTED", 10))) {
                wrong.add(name + " " + n);
            }
        }
        // Without the scan: whatever name the code finds, it is not taken for the parameter.
        for (String name : List.of("a.x", "a#x", "a#.x")) {
            for (int i = 0; i < 10; i++) {
                ObligationRunner o = new ObligationRunner(StateMachineProgram.builder().process("P",
                        State.of("p", SymInt.of(0)), new MakesAVariable(name)).build(), 1, List.of(zero));
                o.scanCode = false;
                Report r = o.run();
                assertEquals(Answer.UNSUPPORTED, r.answer(), "without the scan, " + name + ": " + r);
            }
        }
        assertEquals(List.of(), wrong);
    }
}
