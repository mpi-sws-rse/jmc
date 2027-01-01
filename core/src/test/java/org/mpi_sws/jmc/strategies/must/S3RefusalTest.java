package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.summary.SetIndex;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.function.LongFunction;

/** What must refuses although a solver is there, each beside a program that is allowed. S3-TESTS, section 8. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3RefusalTest {

    private static final S3Support.Proc ONE = c -> c.eval(X.gt(0));

    /** A split control that never splits. */
    private static final class NoSplit implements MustStrategy.SplitControl {
        @Override
        public int splitThreshold() {
            return 1_000_000;
        }

        @Override
        public void outcome(boolean blocked, GraphCanon canon, LongFunction<String> names) {}

        @Override
        public boolean atBoundary(MustStrategy.SplitView view) {
            return false;
        }

        @Override
        public void segmentDone(MustStrategy.Segment segment) {}

        @Override
        public OptionalInt nextItem() {
            return OptionalInt.empty();
        }
    }

    /** An object of the interface that nobody should call. */
    private static <T> T unused(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            throw new AssertionError("called: " + m);
        }));
    }

    private static S3Support.Setup setup() {
        return new S3Support.Setup();
    }

    /** A refusal of the first condition: a rule, no unknown, nothing counted. */
    private static void refused(S3Support.Run r, String where) {
        failed(r, "must: ", where, "supported");
        assertEquals(MpFailureKind.RULE, r.s.failureKind(), r.text());
        assertNull(r.s.unknown(), r.text());
        assertTrue(List.of("(0,0)", "(split)").contains(r.counts()), r.text());
        assertFalse(S3Support.chain(r.thrown).contains("NullPointerException"), r.text());
    }

    @Test
    void f1_f5_modes() {
        refused(run(prog("F1", ONE), setup().configure(s -> s.setSplitControl(new NoSplit()))), "in a split run");
        refused(run(prog("F5", ONE), setup().configure(MustStrategy::recordDeclarations)),
                "with recorded declared states");
        count(prog("F0", ONE), 2, 0);
    }

    @Test
    void f2_summaries() {
        refused(run(prog("F2/export", ONE), setup().roles("p0")), "in an export");
        refused(run(prog("F2/online", ONE), setup().roles("p0").configure(s -> s.checkAgainst(new SetIndex()))),
                "in a run with the online check");
        refused(run(prog("F2/witnesses", ONE), setup().roles("p0").configure(s -> {
            s.checkAgainst(new SetIndex());
            s.writeWitnesses(unused(MustStrategy.WitnessSink.class));
        })), "in a run that writes witnesses");
        refused(run(prog("F2/graphs", ONE), setup().roles("p0")
                .configure(s -> s.writeGraphs(unused(MustStrategy.GraphSink.class)))),
                "in a run that writes the graph store");
    }

    @Test
    void f3_f4_memory() {
        refused(run(prog("F3", ONE), setup().property("jmc.must.memory")), "with shared memory");
        refused(run(prog("F4", ONE), setup().property("jmc.must.ownership")), "with the ownership check");
        count(prog("F0", ONE), 2, 0);
    }

    /** The receiver first: the guard runs on the scheduler's thread; the sender first: on the receiver's. */
    @Test
    void f6_guard() {
        for (boolean receiverFirst : new boolean[] {false, true}) {
            IntFunction<S3Support.Proc> guarded = kind -> c -> c.recv(m -> kind == 0 ? Symbolic.eval(m.first().gt(0))
                    : Symbolic.eval(SymBool.of(true)));
            S3Support.Proc sender = c -> c.send(receiverFirst ? 0 : 1, X);
            refused(run(receiverFirst ? prog("F6/r", guarded.apply(0), sender) : prog("F6/s", sender, guarded.apply(0)),
                    setup()), "inside a receive guard");
            count(receiverFirst ? prog("F6c/r", guarded.apply(1), sender) : prog("F6c/s", sender, guarded.apply(1)),
                    1, 0);
        }
    }

    @Test
    void f7_f12_main() {
        refused(run(prog("F7", ONE), setup().main(() -> Symbolic.eval(X.gt(0)))), "evaluated by main");
        count(prog("F7c", ONE), setup().main(() -> assertTrue(Symbolic.eval(SymBool.of(true)))), 2, 0);
        refused(run(prog("F12", c -> c.choose(2)), setup().main(() -> {
            try {
                Symbolic.eval(X.gt(0));
            } catch (Throwable t) {
                // the program goes on
            }
        })), "evaluated by main");
    }

    @Test
    void f8_legacyEvents() {
        for (JmcRuntimeEvent.Type t : List.of(JmcRuntimeEvent.Type.SYMBOLIC_EVENT,
                JmcRuntimeEvent.Type.SYMB_ASSERT_EVENT, JmcRuntimeEvent.Type.SYMB_ASSUME_EVENT,
                JmcRuntimeEvent.Type.SYMB_ARTH_EVENT)) {
            refused(run(prog("F8/" + t, c -> JmcRuntime.updateEventAndYield(new JmcRuntimeEvent.Builder().type(t)
                    .taskId(JmcRuntime.currentTask()).build())), setup()), "the legacy symbolic event " + t);
        }
    }

    @Test
    void f10_afterABlock() {
        S3Support.Proc p = c -> {
            try {
                c.recv();
            } finally {
                c.eval(X.gt(0));
            }
        };
        // The process waits for ever, so nobody asks for the condition.
        S3Support.Run r = run(prog("F10", p), setup());
        assertNull(r.thrown, r.text());
        assertEquals("(0,1)", r.counts(), r.text());
        assertEquals(0, r.questions, r.text());
        count(prog("F10c", c -> c.send(1, X), p), 2, 0);
    }

    @Test
    void f11_noSolver() {
        for (String solver : new String[] {"off", null, "cvc5"}) {
            S3Support.Run r = run(prog("F11/" + solver, ONE), setup().solver(solver));
            refused(r, "without a path solver");
            assertEquals(0, r.solvers.size(), r.text());
        }
        refused(run(prog("F11/caught", c -> {
            try {
                c.eval(X.gt(0));
            } catch (Throwable t) {
                // the program goes on
            }
        }), setup().solver("off")), "without a path solver");
        count(prog("F11/Z3", ONE), setup().solver("Z3"), 2, 0);
    }

    // ---- replay with another program

    private static void drifts(String name, IntFunction<S3Support.Proc> byIteration) {
        AtomicInteger n = new AtomicInteger();
        S3Support.Run r = failed(run(prog(name, c -> byIteration.apply(n.getAndIncrement()).run(c)), setup()),
                "replay drift");
        assertEquals(2, r.started, r.text());
        assertEquals(1, r.s.distinctCompleteGraphs(), r.text());
        assertNull(r.s.unknown(), r.text());
    }

    @Test
    void g1_g2_g3_g4_drift() {
        drifts("G1", k -> c -> c.eval(X.gt(k)));
        drifts("G2", k -> c -> c.eval((k == 0 ? X.plus(1) : SymInt.of(1).plus(X)).gt(0)));
        drifts("G3", k -> c -> {
            if (k == 0) {
                c.eval(X.gt(0));
            } else {
                c.choose(2);
            }
        });
        drifts("G4", k -> c -> {
            if (k == 0) {
                c.eval(X.gt(0));
            }
        });
        count(prog("G0", c -> c.eval(SymInt.variable(new String("x")).plus(1).gt(0))), 2, 0);
    }

    /** P8a: the cutoff mode has no solver. */
    @Test
    void p8a_cutoffMode_refusesTheSetters() throws Exception {
        String out = S1RefusalTest.cutoff(CutoffSetters.class, "x");
        assertEquals("IllegalStateException IllegalStateException", out);
    }

    /** Asks for both in the engine of a cutoff run. */
    static final class CutoffSetters {
        private CutoffSetters() {}

        /**
         * Prints what the two setters throw.
         *
         * @param args unused
         */
        public static void main(String[] args) {
            StringBuilder out = new StringBuilder();
            CutoffRun.run(() -> { }, CutoffRun.Options.defaults().withReportPath(S3Support.REPORT + "/setters"),
                    control -> {
                        MustStrategy s = new MustStrategy(control);
                        out.append(assertThrows(RuntimeException.class, () -> s.setSolver("z3")).getClass()
                                .getSimpleName()).append(' ');
                        out.append(assertThrows(RuntimeException.class, () -> s.setBaseConstraint(X.gt(0))).getClass()
                                .getSimpleName());
                        return s;
                    });
            System.out.println("\nS1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
