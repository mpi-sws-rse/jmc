package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.summary.SetIndex;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

/** What stays refused, in a program where a revisit deletes a condition. S4-TESTS.md, section 12. */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4RefusalTest {

    private static final S3Support.Prog T1 = prog("T1", c -> {
        c.tryRecv();
        c.eval(X.gt(0));
    }, c -> c.send(0, X));

    private static S3Support.Setup setup() {
        return new S3Support.Setup();
    }

    private static void refused(S3Support.Run r, String where) {
        failed(r, "must: ", where, "supported");
        assertEquals(MpFailureKind.RULE, r.s.failureKind(), r.text());
        assertNull(r.s.unknown(), r.text());
        assertFalse(S3Support.chain(r.thrown).contains("deletes a symbolic condition"), r.text());
        assertTrue(List.of("(0,0)", "(split)").contains(r.counts()), r.text());
    }

    private static <T> T unused(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            throw new AssertionError("called: " + m);
        }));
    }

    @Test
    void n0_theProgramItself() {
        S3Support.count(T1, 4, 0);
    }

    @Test
    void n1_split() {
        refused(run(T1, setup().configure(s -> s.setSplitControl(new MustStrategy.SplitControl() {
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
        }))), "in a split run");
    }

    @Test
    void n2_summaries() {
        refused(run(T1, setup().roles("p0", "p1")), "in an export");
        refused(run(T1, setup().roles("p0", "p1").configure(s -> s.checkAgainst(new SetIndex()))),
                "in a run with the online check");
        refused(run(T1, setup().roles("p0", "p1").configure(s -> {
            s.checkAgainst(new SetIndex());
            s.writeWitnesses(unused(MustStrategy.WitnessSink.class));
        })), "in a run that writes witnesses");
        refused(run(T1, setup().roles("p0", "p1").configure(s -> s.writeGraphs(unused(MustStrategy.GraphSink.class)))),
                "in a run that writes the graph store");
    }

    @Test
    void n3_n4_n5_modes() {
        refused(run(T1, setup().property("jmc.must.memory")), "with shared memory");
        refused(run(T1, setup().property("jmc.must.ownership")), "with the ownership check");
        refused(run(T1, setup().configure(MustStrategy::recordDeclarations)), "with recorded declared states");
    }

    @Test
    void n6_guard() {
        refused(run(prog("N6", c -> {
            c.tryRecv(m -> Symbolic.eval(m.first().gt(0)));
            c.eval(X.gt(0));
        }, c -> c.send(0, X)), setup()), "inside a receive guard");
    }

    @Test
    void n7_main() {
        refused(run(T1, setup().main(() -> Symbolic.eval(X.gt(0)))), "evaluated by main");
    }

    @Test
    void n8_legacyEvents() {
        for (JmcRuntimeEvent.Type t : List.of(JmcRuntimeEvent.Type.SYMBOLIC_EVENT,
                JmcRuntimeEvent.Type.SYMB_ASSERT_EVENT, JmcRuntimeEvent.Type.SYMB_ASSUME_EVENT,
                JmcRuntimeEvent.Type.SYMB_ARTH_EVENT)) {
            refused(run(prog("N8/" + t, c -> {
                c.tryRecv();
                JmcRuntime.updateEventAndYield(new JmcRuntimeEvent.Builder().type(t)
                        .taskId(JmcRuntime.currentTask()).build());
            }, c -> c.send(0, X)), setup()), "the legacy symbolic event " + t);
        }
    }

    @Test
    void n9_afterABlock_andNoSolver() {
        S3Support.Run blocked = run(prog("N9", c -> {
            c.tryRecv();
            try {
                c.recv();
            } finally {
                c.eval(X.gt(0));
            }
        }), setup());
        // The process waits for ever, so nobody asks for the condition.
        assertNull(blocked.thrown, blocked.text());
        assertEquals("(0,1)", blocked.counts(), blocked.text());
        for (String solver : new String[] {"off", null, "cvc5"}) {
            refused(run(T1, setup().solver(solver)), "without a path solver");
        }
    }

    @Test
    void n10_cutoffMode() throws Exception {
        assertEquals("UNKNOWN FOREIGN_EVENT", S1RefusalTest.cutoff(Cutoff.class, "t1"));
    }

    /** T1 in a cutoff run. */
    static final class Cutoff {
        private Cutoff() {}

        /**
         * Prints the verdict.
         *
         * @param args unused
         */
        public static void main(String[] args) {
            var v = CutoffRun.run(() -> {
                MpProcess.Pending r = MpProcess.create("r");
                MpProcess.Pending s = MpProcess.create("s");
                r.start(() -> {
                    Channel.tryRecv(CommunicationModel.ASYN, m -> true);
                    Symbolic.eval(X.gt(0));
                });
                s.start(() -> Channel.send(CommunicationModel.ASYN, r.tid(),
                        new S3Support.Msg(1, 0, List.of(SymInt.of(1)))));
            }, CutoffRun.Options.defaults().withReportPath(S3Support.REPORT + "/n10")).verdict();
            System.out.println("\nS1-CUTOFF " + v.kind() + " " + v.reason());
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
