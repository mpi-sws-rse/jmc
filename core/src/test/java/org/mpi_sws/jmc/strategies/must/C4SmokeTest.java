package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Backward revisits that delete symbolic conditions: the programs of DESIGN-P1, section 12, C4, and more.
 *
 * <p>How the counts are derived. An execution is a graph: a source for each receive, an index for each choice, an
 * outcome for each condition. The conditions have the outcomes that some values of the variables give, and each graph
 * is explored once. So the count is the number of pairs of a reads-from and a possible vector of outcomes; it does not
 * depend on the order of the processes.
 */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C4SmokeTest {

    private static final String REPORT = "build/test-results/c4-smoke";

    /** A message, the {@code nr}-th of its sender. */
    record Msg(int from, int nr, SymInt v) implements MpMessage {}

    private interface Body {
        void run(Proc p);
    }

    /** What a process does. It logs the source of each receive, each outcome and each index. */
    private static final class Proc {
        private final int me;
        private final CommunicationModel model;
        private final Tid[] ids;
        private final SymInt[] values;
        private final StringBuilder log = new StringBuilder();
        private int sent;

        Proc(int me, CommunicationModel model, Tid[] ids, SymInt[] values) {
            this.me = me;
            this.model = model;
            this.ids = ids;
            this.values = values;
        }

        /** The variable x, or a number in its place. */
        SymInt x() {
            return values[0];
        }

        SymInt y() {
            return values[1];
        }

        boolean eval(SymBool f) {
            boolean b = Symbolic.eval(f);
            log.append(b ? 't' : 'f');
            return b;
        }

        void assume(SymBool f) {
            MpProcess.assume(eval(f));
        }

        int choose(int n) {
            int i = Nondet.chooseIndex(n);
            log.append(i);
            return i;
        }

        void send(int to, SymInt v) {
            Channel.send(model, ids[to], new Msg(me, sent++, v));
        }

        void send(int to) {
            send(to, SymInt.of(1));
        }

        Msg recv() {
            log.append('?');
            return read((Msg) Channel.recv(model));
        }

        /** {@code null} for no message. */
        Msg tryRecv() {
            return read((Msg) Channel.tryRecv(model).orElse(null));
        }

        private Msg read(Msg m) {
            log.append(m == null ? "_" : m.from() + "." + m.nr());
            return m;
        }
    }

    /** A check of some processes, which get their ids in this order. */
    private static final class Run {
        final MustStrategy must = new MustStrategy(1L, REPORT);
        final List<Body> bodies;
        CommunicationModel model = CommunicationModel.ASYN;
        PathSolver solver;
        Throwable thrown;
        /** Questions to Z3. */
        int questions;
        /** The question, from 0, that is not decided; negative for none. */
        int undecided = -1;
        /** Questions about a deleted condition. */
        int deleted;
        /** With numbers: main chooses the values of the variables between {@code -range} and {@code range}. */
        int range;
        int variables;
        final List<String> logs = new ArrayList<>();
        final Set<Object> graphs = new HashSet<>();
        final List<String> disagreements = Collections.synchronizedList(new ArrayList<>());
        private volatile Proc[] now = {};

        Run(Body... bodies) {
            this.bodies = List.of(bodies);
            must.setSolver("z3");
            must.newSolver = () -> {
                solver = new PathSolver(JmcRefusal::ownThread);
                solver.beforeQuery(() -> {
                    if (questions++ == undecided) {
                        throw new IllegalStateException("injected");
                    }
                });
                return solver;
            };
            must.solverHook = at -> deleted += at == MustStrategy.SolverStep.DELETED ? 1 : 0;
            must.setIterationListener(new IterationListener() {
                @Override
                public boolean iterationEnded(Finished f) {
                    logs.add(Arrays.stream(now).map(p -> p.log.toString()).toList().toString());
                    graphs.add(f.graph().canon());
                    compareSolver();
                    return true;
                }

                @Override
                public void eventRaised(JmcRuntimeEvent event) {
                    compareSolver();
                }
            });
        }

        Run model(CommunicationModel m) {
            model = m;
            return this;
        }

        Run base(SymBool b) {
            must.setBaseConstraint(b);
            return this;
        }

        /** Between two events the solver keeps the base and the conditions of the graph, in order (section 5). */
        private void compareSolver() {
            if (solver == null || solver.terminated() || must.unknown() != null) {
                return;
            }
            List<SymBool> wanted = new ArrayList<>();
            SymBool base = (SymBool) S1RefusalTest.field(must, "baseConstraint");
            wanted.add(base == null ? SymBool.of(true) : base);
            for (Graph.Node n : ((Graph) S1RefusalTest.field(must, "graph")).nodesByStamp()) {
                if (n.label instanceof MpLabel.Constraint c) {
                    wanted.add(c.taken() ? c.formula() : c.formula().not());
                }
            }
            List<?> kept = S3Support.kept(solver);
            if (!wanted.equals(kept)) {
                disagreements.add("the graph has " + wanted + ", the solver " + kept);
            }
        }

        private void main() {
            SymInt[] values = {SymInt.variable("x"), SymInt.variable("y")};
            for (int i = 0; i < variables; i++) {
                values[i] = SymInt.of(Nondet.chooseIndex(2 * range + 1) - range);
            }
            int n = bodies.size();
            Tid[] ids = new Tid[n];
            Proc[] all = new Proc[n];
            List<MpProcess.Pending> made = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                made.add(MpProcess.create("p" + i));
                ids[i] = made.get(i).tid();
                all[i] = new Proc(i, model, ids, values);
            }
            now = all;
            List<MpProcess.Handle> handles = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int me = i;
                handles.add(made.get(i).start(() -> bodies.get(me).run(all[me])));
            }
            handles.forEach(MpProcess.Handle::await);
        }

        Run check() {
            return check(() -> MpProcess.runMain(this::main));
        }

        Run check(Runnable program) {
            thrown = null;
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> must)
                        .numIterations(1_000_000).reportPath(REPORT).build())
                        .check(new JmcFunctionalTestTarget("c4", program::run));
            } catch (Throwable t) {
                thrown = t;
            }
            return this;
        }

        String text() {
            return "(" + must.distinctCompleteGraphs() + "," + must.distinctBlockedGraphs() + ") iterations="
                    + must.iterations() + " questions=" + questions + " unknown=" + must.unknown() + " logs=" + logs
                    + " thrown=" + S1RefusalTest.chain(thrown);
        }

        /** A complete exploration that found each graph once. */
        Run complete() {
            assertNull(thrown, this::text);
            assertNull(must.unknown());
            assertTrue(must.exhausted(), this::text);
            assertEquals(must.iterations(), graphs.size(), this::text);
            assertEquals(must.iterations(), new HashSet<>(logs).size(), this::text);
            assertEquals(List.of(), disagreements);
            return this;
        }

        Run counts(int complete, int blocked) {
            check().complete();
            assertEquals(List.of(complete, blocked),
                    List.of(must.distinctCompleteGraphs(), must.distinctBlockedGraphs()), this::text);
            assertEquals(complete + blocked, must.iterations(), this::text);
            return this;
        }

        Run unknown() {
            assertNotNull(thrown, this::text);
            assertTrue(S1RefusalTest.chain(thrown).contains("must: verdict unknown: "), this::text);
            assertNotNull(must.unknown());
            assertEquals(MpFailureKind.RULE, must.failureKind());
            assertFalse(must.exhausted());
            return this;
        }
    }

    // ------------------------------------------------------------------ the programs of the design

    private static final Body TRY = p -> p.tryRecv();
    private static final Body POSITIVE = p -> p.eval(p.x().gt(0));
    private static final Body TRY_THEN_POSITIVE = p -> {
        p.tryRecv();
        p.eval(p.x().gt(0));
    };
    private static final Body TWO_CONDITIONS = p -> {
        p.eval(p.x().gt(0));
        p.eval(p.x().lt(0));
    };

    private static Body sendTo(int receiver) {
        return p -> p.send(receiver);
    }

    private static Body retained(int receiver) {
        return p -> {
            p.eval(p.x().le(0));
            p.send(receiver);
        };
    }

    /**
     * 2 sources x 2 outcomes. Questions: 2 for the condition, 1 for the revisit (true: made); after the revisit 2; in
     * the execution of the false side 1 for the revisit (true is possible: not made). The other false side asks none.
     */
    @Test
    void deletedCondition() {
        Run r = new Run(TRY_THEN_POSITIVE, sendTo(0)).counts(4, 0);
        assertEquals(6, r.questions);
        assertEquals(2, r.deleted);
    }

    /** P2 sends only if x <= 0: no message for x > 0, and two sources for x <= 0. */
    @Test
    void threeGraphs() {
        new Run(TRY_THEN_POSITIVE, p -> {
            if (!p.eval(p.x().gt(0))) {
                p.send(0);
            }
        }).counts(3, 0);
    }

    /** 2 sources x 3 pairs of outcomes: tf, ft, ff; in every order of the processes. */
    @Test
    void twoConditions() {
        new Run(TRY, TWO_CONDITIONS, sendTo(0)).counts(6, 0);
        new Run(TRY, sendTo(0), TWO_CONDITIONS).counts(6, 0);
        new Run(TWO_CONDITIONS, TRY, sendTo(1)).counts(6, 0);
        new Run(sendTo(1), TRY, TWO_CONDITIONS).counts(6, 0);
        new Run(TWO_CONDITIONS, sendTo(2), TRY).counts(6, 0);
        new Run(sendTo(2), TWO_CONDITIONS, TRY).counts(6, 0);
    }

    /** As before; the outcome of x <= 0 follows from the one of x > 0. In every order. */
    @Test
    void retainedCondition() {
        new Run(TRY, TWO_CONDITIONS, retained(0)).counts(6, 0);
        new Run(TRY, retained(0), TWO_CONDITIONS).counts(6, 0);
        new Run(TWO_CONDITIONS, TRY, retained(1)).counts(6, 0);
        new Run(retained(1), TRY, TWO_CONDITIONS).counts(6, 0);
        new Run(TWO_CONDITIONS, retained(2), TRY).counts(6, 0);
        new Run(retained(2), TWO_CONDITIONS, TRY).counts(6, 0);
    }

    /** The message x is sent only if x > 0: no message for x <= 0; two sources for x > 0, and then m > 0 holds. */
    @Test
    void conditionInThePrefixOfTheSend() {
        new Run(p -> {
            Msg m = p.tryRecv();
            if (m != null) {
                assertTrue(p.eval(m.v().gt(0)));
            }
        }, p -> {
            if (p.eval(p.x().gt(0))) {
                p.send(0, p.x());
            }
        }).counts(3, 0);
    }

    // ------------------------------------------------------------------ more programs

    /** With a base constraint one outcome is left: 2 sources x 1. For x <= 0 the deleted outcome is a forced false. */
    @Test
    void baseConstraint() {
        SymInt x = SymInt.variable("x");
        new Run(TRY_THEN_POSITIVE, sendTo(0)).base(x.gt(0)).counts(2, 0);
        new Run(TRY_THEN_POSITIVE, sendTo(0)).base(x.le(0)).counts(2, 0);
    }

    /** 2 sources x 4 vectors of x > 0, x > 1, x > 2: ttt, ttf, tff, fff. */
    @Test
    void threeConditions() {
        new Run(p -> {
            p.tryRecv();
            for (int i = 0; i < 3; i++) {
                p.eval(p.x().gt(i));
            }
        }, sendTo(0)).counts(8, 0);
    }

    /**
     * Two receives. One message: 3 pairs of sources (none, first, second) x 3 vectors (tt, tf, ff) = 9. Two senders: 7
     * pairs (none; one of two at one of two places: 4; both: 2) x 2 outcomes = 14.
     */
    @Test
    void twoReceives() {
        new Run(p -> {
            p.tryRecv();
            p.eval(p.x().gt(0));
            p.tryRecv();
            p.eval(p.x().gt(1));
        }, sendTo(0)).counts(9, 0);
        new Run(p -> {
            p.tryRecv();
            p.eval(p.x().gt(0));
            p.tryRecv();
        }, sendTo(0), sendTo(0)).counts(14, 0);
    }

    /** Blocking receives: 2 orders of the two messages x 2 outcomes. */
    @Test
    void blockingReceives() {
        new Run(sendTo(1), p -> {
            p.recv();
            p.eval(p.x().gt(0));
            p.recv();
        }, sendTo(1)).counts(4, 0);
    }

    /** The deleted condition is about the message read before: 2 for none (x > 0), 2 for x + 1 > 0. */
    @Test
    void conditionOnTheMessage() {
        new Run(p -> {
            Msg m = p.tryRecv();
            p.eval((m == null ? p.x() : m.v()).gt(0));
        }, p -> p.send(0, p.x().plus(1))).counts(4, 0);
    }

    /** 2 sources x (2 choices x 2 outcomes); a deleted choice and a deleted condition. */
    @Test
    void choiceAndCondition() {
        new Run(TRY, p -> {
            p.choose(2);
            p.eval(p.x().gt(0));
        }, sendTo(0)).counts(8, 0);
    }

    /** 2 sources; for each, x > 0 is complete and x <= 0 blocks. */
    @Test
    void failedAssume() {
        new Run(p -> {
            p.tryRecv();
            p.assume(p.x().gt(0));
        }, sendTo(0)).counts(2, 2);
    }

    /**
     * The worker reads the message or not (2). If x > 0 it sends to the receiver: 2 sources x 2 outcomes of x > 1; else
     * 1 source and x > 1 is false. 2 x (4 + 1), in every order.
     */
    @Test
    void relay() {
        for (List<Integer> o : S3Support.orders(3)) {
            Body[] all = new Body[3];
            int receiver = o.get(0);
            int worker = o.get(1);
            all[receiver] = p -> {
                p.tryRecv();
                p.eval(p.x().gt(1));
            };
            all[worker] = p -> {
                p.tryRecv();
                if (p.eval(p.x().gt(0))) {
                    p.send(receiver);
                }
            };
            all[o.get(2)] = sendTo(worker);
            new Run(all).counts(10, 0);
        }
    }

    /** One message, so all models agree: as {@link #deletedCondition}. */
    @Test
    void otherModels() {
        for (CommunicationModel m : List.of(CommunicationModel.P2P, CommunicationModel.CD)) {
            new Run(TRY_THEN_POSITIVE, sendTo(0)).model(m).counts(4, 0);
            new Run(TRY, TWO_CONDITIONS, retained(0)).model(m).counts(6, 0);
        }
    }

    // ------------------------------------------------------------------ no answer

    /** Each question in turn is not decided, also those about deleted conditions. The program catches all it can. */
    @Test
    void anyUndecidedQuestion_isUnknown() {
        Body caught = p -> {
            try {
                retained(0).run(p);
            } catch (RuntimeException e) {
                // caught, as a program may do
            }
        };
        int all = new Run(TRY, TWO_CONDITIONS, caught).counts(6, 0).questions;
        int revisits = 0;
        for (int k = 0; k < all; k++) {
            Run r = new Run(TRY, TWO_CONDITIONS, caught);
            r.undecided = k;
            r.check().unknown();
            assertTrue(r.must.unknown().contains("injected"), r.text());
            boolean revisit = r.must.unknown().contains("backward revisit");
            // None is asked afterwards, but the two about a new condition are asked together.
            assertTrue(r.questions == k + 1 || !revisit && r.questions == k + 2, r.text());
            revisits += revisit ? 1 : 0;
        }
        // From (t,f; f) two questions, from (f,t; t) two, from (f,f; t) two, the second of which rules it out; after
        // the revisits the send is replayed.
        assertEquals(6, revisits);
    }

    private static void raise(String kind) {
        switch (kind) {
            case "memory" -> throw new OutOfMemoryError("injected");
            case "stack" -> throw new StackOverflowError("injected");
            case "halt" -> throw HaltExecutionException.error("injected");
            default -> throw new IllegalStateException("injected");
        }
    }

    /** Anything thrown before the decision; the program catches it and sends again. No revisit is lost silently. */
    @Test
    void failureBeforeTheDecision_isUnknown() {
        for (String kind : List.of("memory", "stack", "halt", "other")) {
            AtomicInteger calls = new AtomicInteger();
            Run r = new Run(TRY_THEN_POSITIVE, p -> {
                for (int i = 0; i < 2; i++) {
                    try {
                        p.send(0);
                    } catch (Throwable t) {
                        // caught, as a program may do
                    }
                }
            });
            r.must.solverHook = at -> {
                if (at == MustStrategy.SolverStep.DELETED && calls.getAndIncrement() == 0) {
                    raise(kind);
                }
            };
            r.check().unknown();
            assertTrue(r.must.unknown().contains("injected"), r.text());
            assertEquals(1, calls.get(), "the second send asks nothing");
            assertEquals(1, r.must.iterations());
        }
    }

    @Test
    void closedSolver_isUnknown() {
        Run[] r = new Run[1];
        r[0] = new Run(TRY_THEN_POSITIVE, p -> {
            r[0].solver.close();
            p.send(0);
        });
        r[0].check().unknown();
        assertTrue(r[0].must.unknown().contains("closed"), r[0].text());
    }

    /**
     * The iteration ends while the sender waits for the solver, since the check thread is interrupted. The sender gets
     * the runtime's exit; no item, no verdict and no failure comes of it.
     */
    @Test
    void iterationThatEndsDuringTheQuestion_leavesNoTrace() throws Exception {
        AtomicReference<Throwable> seen = new AtomicReference<>();
        Thread[] check = new Thread[1];
        Run r = new Run(TRY_THEN_POSITIVE, p -> {
            try {
                p.send(0);
            } catch (Throwable t) {
                seen.set(t);
                throw t;
            }
        });
        int[] asked = {0};
        r.must.newSolver = () -> {
            check[0] = Thread.currentThread();
            r.solver = new PathSolver(JmcRefusal::ownThread);
            r.solver.beforeQuery(() -> {
                // The first two are for the new condition.
                if (++asked[0] == 3) {
                    check[0].interrupt();
                    Thread.sleep(3_000);
                }
            });
            return r.solver;
        };
        r.check();
        assertTrue(S1RefusalTest.chain(r.thrown).contains("Interrupted"), r.text());
        for (int i = 0; seen.get() == null && i < 1000; i++) {
            Thread.sleep(10);
        }
        assertEquals(3, asked[0]);
        assertTrue(seen.get() instanceof ThreadExit, String.valueOf(seen.get()));
        assertNull(r.must.unknown());
        assertEquals(1, ((Deque<?>) S1RefusalTest.field(r.must, "stack")).size(), "only the false side");
    }

    // ------------------------------------------------------------------ the marks of a fault

    /** A true outcome that the solver finds impossible is an error of JMC, not a revisit to leave out. */
    @Test
    void trueOutcomeThatIsImpossible_isAnInternalError() throws Exception {
        Graph g = new Graph();
        Graph.Node receive = g.append(2, new MpLabel.Recv(CommunicationModel.ASYN, false), m -> true);
        g.setBottom(receive.key);
        SymInt x = SymInt.variable("x");
        g.append(2, new MpLabel.Constraint(x.gt(0).and(x.lt(0)), true), null);
        Graph.Node send = g.append(3, new MpLabel.Send(CommunicationModel.ASYN, Tid.of(2), new Msg(1, 0, x)), null);
        MustStrategy must = new MustStrategy(1L, REPORT);
        try (PathSolver solver = new PathSolver()) {
            set(must, "graph", g);
            set(must, "solver", solver);
            Method revisits = MustStrategy.class.getDeclaredMethod("backwardRevisits", Graph.Node.class);
            revisits.setAccessible(true);
            Throwable thrown = assertThrows(InvocationTargetException.class, () -> revisits.invoke(must, send))
                    .getCause();
            assertTrue(thrown.getMessage().contains("must: internal error: the symbolic condition"),
                    thrown.getMessage());
        }
        assertNull(must.unknown());
        assertFalse(must.exhausted());
    }

    private static void set(MustStrategy s, String name, Object value) throws ReflectiveOperationException {
        java.lang.reflect.Field f = MustStrategy.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(s, value);
    }

    /** The text of a refusal cannot be built, as for lack of memory: the refusal is recorded all the same. */
    @Test
    void refusalWithoutItsText_isRecorded() {
        MustStrategy must = new MustStrategy(1L, REPORT);
        JmcRuntimeEvent event = new JmcRuntimeEvent(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT, 2L) {
            @Override
            public Long getTaskId() {
                throw new OutOfMemoryError("injected");
            }
        };
        assertThrows(OutOfMemoryError.class, () -> must.updateEvent(event));
        assertEquals("a fault at a symbolic condition, whose details could not be written",
                S1RefusalTest.field(must, "fault"));
        assertEquals(true, S1RefusalTest.field(must, "symbolicFault"));
    }

    /**
     * In the second execution main starts neither process. The guide has a send of the first one and a condition of
     * the second one; the fault names the first, and still the exploration is not called complete.
     */
    @Test
    void guideWithUnreachedCondition_isNotExhausted() {
        AtomicInteger starts = new AtomicInteger();
        Run r = new Run();
        r.check(() -> MpProcess.runMain(() -> {
            if (starts.getAndIncrement() == 0) {
                MpProcess.Pending first = MpProcess.create("first");
                MpProcess.Pending second = MpProcess.create("second");
                Tid to = second.tid();
                MpProcess.Handle a = first.start(
                        () -> Channel.send(CommunicationModel.ASYN, to, new Msg(0, 0, SymInt.of(1))));
                MpProcess.Handle b = second.start(() -> Symbolic.eval(SymInt.variable("x").gt(0)));
                a.await();
                b.await();
            }
        }));
        assertTrue(S1RefusalTest.chain(r.thrown).contains("must: replay drift: task 2 ended at guide position 0 of 1"),
                r.text());
        assertTrue(((Deque<?>) S1RefusalTest.field(r.must, "stack")).isEmpty());
        assertFalse(r.must.exhausted());
    }

    /** In the second execution the only process ends, or chooses, where the guide has a send and then a condition. */
    @Test
    void guideWithConditionBehindTheDrift_isNotExhausted() {
        for (boolean ends : new boolean[] {true, false}) {
            AtomicInteger starts = new AtomicInteger();
            Run r = new Run(p -> {
                if (starts.getAndIncrement() == 0) {
                    p.send(0);
                    p.eval(p.x().gt(0));
                } else if (!ends) {
                    Nondet.chooseIndex(2);
                }
            }).check();
            assertTrue(S1RefusalTest.chain(r.thrown).contains("must: replay drift: task "), r.text());
            assertTrue(((Deque<?>) S1RefusalTest.field(r.must, "stack")).isEmpty());
            assertFalse(r.must.exhausted(), r.text());
        }
    }

    private static final String USED = "must: this strategy object was used for a check before";

    /** A second check with the object is refused before it runs anything, and nothing of the first is its result. */
    private static void refusedAgain(Run r) {
        int iterations = r.must.iterations();
        int graphs = r.must.distinctCompleteGraphs() + r.must.distinctBlockedGraphs();
        List<String> logs = List.copyOf(r.logs);
        r.undecided = -1;
        r.check();
        assertTrue(S1RefusalTest.chain(r.thrown).contains(USED), r.text());
        assertFalse(r.must.exhausted());
        assertEquals(iterations, r.must.iterations());
        assertEquals(graphs, r.must.distinctCompleteGraphs() + r.must.distinctBlockedGraphs());
        assertEquals(logs, r.logs);
    }

    @Test
    void secondCheckWithTheObject_isRefused() {
        // After a complete check, also one with a blocked graph.
        refusedAgain(new Run(POSITIVE).counts(2, 0));
        refusedAgain(new Run(p -> p.recv()).counts(0, 1));
        // After an undecided question: x > 0 false is left on the stack.
        Run undecided = new Run(TWO_CONDITIONS);
        undecided.undecided = 2;
        refusedAgain(undecided.check().unknown());
        // After a refusal.
        Run refused = new Run(POSITIVE);
        refused.must.setSolver("off");
        refused.check();
        assertTrue(S1RefusalTest.chain(refused.thrown).contains("without a path solver"), refused.text());
        refused.must.setSolver("z3");
        refusedAgain(refused);
    }

    /** The report of the refused check has no count of the first one. */
    @Test
    void secondCheckWithTheObject_reportsNoCount() {
        Run r = new Run(p -> p.recv()).counts(0, 1);
        JmcModelCheckerReport report = new JmcModelCheckerReport(REPORT);
        assertThrows(HaltExecutionException.class, () -> r.must.initIteration(0, report));
        r.must.resetIteration(0);
        r.must.teardown(report);
        assertEquals(0, report.getBlockedIterations());
        assertEquals(1, r.must.iterations());
    }

    // ------------------------------------------------------------------ numbers in place of the variables

    /**
     * The same processes, where main chooses the values of the variables: the conditions are constants then and no
     * solver is used. The pairs of sources and outcomes that occur for some value must be those of the run with
     * variables, and that run must find each once.
     */
    private static Run compare(int range, int variables, CommunicationModel model, Body... bodies) {
        Run r = new Run(bodies).model(model).check().complete();
        Run numbers = new Run(bodies).model(model);
        numbers.must.setSolver("off");
        numbers.range = range;
        numbers.variables = variables;
        numbers.check();
        assertNull(numbers.thrown, numbers::text);
        assertTrue(numbers.must.exhausted());
        assertNull(numbers.solver);
        assertEquals(new TreeSet<>(numbers.logs), new TreeSet<>(r.logs), r::text);
        return r;
    }

    @Test
    void differential_theProgramsAbove() {
        CommunicationModel m = CommunicationModel.ASYN;
        compare(2, 1, m, TRY_THEN_POSITIVE, sendTo(0));
        compare(2, 1, m, TRY, TWO_CONDITIONS, sendTo(0));
        compare(2, 1, m, TRY, TWO_CONDITIONS, retained(0));
        compare(2, 1, m, retained(2), TWO_CONDITIONS, TRY);
        compare(4, 2, m, p -> {
            p.tryRecv();
            p.eval(p.x().lt(p.y()));
            p.tryRecv();
            p.eval(p.y().lt(p.x().plus(1)));
        }, p -> {
            p.eval(p.x().eq(p.y()));
            p.send(0, p.x());
        }, p -> p.send(0, p.y()));
    }

    /** One action. A false condition of kind e passes over the next {@code skip} ones. */
    private record Op(char kind, int left, int right, int relation, int constant, int to, int skip) {}

    /** A variable or the last message, if there is one, compared with a constant or with the other variable. */
    private static SymBool condition(Proc p, Op o, SymInt received, boolean two) {
        SymInt left = o.left() == 2 && received != null ? received : two && o.left() == 1 ? p.y() : p.x();
        SymInt right = two && o.right() == 0 ? (o.left() == 1 ? p.x() : p.y()).plus(o.constant())
                : SymInt.of(o.constant());
        return switch (o.relation()) {
            case 0 -> left.lt(right);
            case 1 -> left.le(right);
            case 2 -> left.gt(right);
            default -> left.eq(right);
        };
    }

    private static Body body(List<Op> ops, boolean two) {
        return p -> {
            SymInt received = null;
            for (int i = 0; i < ops.size(); i++) {
                Op o = ops.get(i);
                switch (o.kind()) {
                    case 'e' -> i += p.eval(condition(p, o, received, two)) ? 0 : o.skip();
                    case 'a' -> p.assume(condition(p, o, received, two));
                    case 'n' -> p.choose(2);
                    case 's' -> p.send(o.to(), o.left() == 0 ? SymInt.of(o.constant())
                            : two && o.right() == 1 ? p.y() : p.x());
                    case 'r' -> received = p.recv().v();
                    default -> {
                        Msg m = p.tryRecv();
                        received = m == null ? received : m.v();
                    }
                }
            }
        };
    }

    private static void random(long seed, int programs, int range, boolean two, int atLeast) {
        Random r = new Random(seed);
        CommunicationModel[] models = {CommunicationModel.ASYN, CommunicationModel.P2P, CommunicationModel.CD};
        int withDeleted = 0;
        int executions = 0;
        int blocked = 0;
        for (int k = 0; k < programs; k++) {
            int n = 2 + r.nextInt(2);
            Body[] bodies = new Body[n];
            List<List<Op>> program = new ArrayList<>();
            for (int p = 0; p < n; p++) {
                List<Op> ops = new ArrayList<>();
                int size = 2 + r.nextInt(3);
                // The first process receives more, the others send more, and mostly to it: a late send to an early
                // receive is what deletes conditions.
                String kinds = p == 0 ? "tttreeens" : "eeeesssstan";
                for (int i = 0; i < size; i++) {
                    int to = p > 0 && r.nextInt(3) > 0 ? 0 : (p + 1 + r.nextInt(n - 1)) % n;
                    ops.add(new Op(kinds.charAt(r.nextInt(kinds.length())), r.nextInt(3), r.nextInt(3), r.nextInt(4),
                            r.nextInt(3) - 1, to, r.nextInt(2)));
                }
                program.add(ops);
                bodies[p] = body(ops, two);
            }
            Run x;
            try {
                x = compare(range, two ? 2 : 1, models[k % 3], bodies);
            } catch (AssertionError e) {
                throw new AssertionError("program " + k + " of seed " + seed + ", " + program, e);
            }
            withDeleted += x.deleted > 0 ? 1 : 0;
            executions += x.must.iterations();
            blocked += x.must.distinctBlockedGraphs();
        }
        System.out.println("C4 random " + seed + ": executions " + executions + ", blocked " + blocked
                + ", programs with a deleted condition " + withDeleted + " of " + programs);
        assertTrue(withDeleted >= atLeast, "too few programs with a deleted condition: " + withDeleted);
    }

    /** Constants from -1 to 1, so -2 to 2 has a solution for every path. */
    @Test
    void differential_oneVariable() {
        random(20261229L, 300, 2, false, 60);
    }

    /**
     * Two variables, compared with constants and with each other plus a constant, from -1 to 1. A strict comparison
     * adds 1, and a shortest path between the nodes 0, x, y has at most 2 edges; so -4 to 4 has a solution for every
     * path.
     */
    @Test
    void differential_twoVariables() {
        random(4L, 60, 4, true, 12);
    }
}
