package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Atomic objects under {@code must} through the real agent launch: {@code java.util.concurrent.atomic} classes,
 * replaced by the agent with JMC's, whose value is a location of the search (this class runs in the {@code
 * testReadValues} task). An operation that reads and writes the value is a read event and a write event, and in every
 * execution no other write to the value comes between them in coherence. Expected numbers of graphs are derived by
 * hand next to each case; a graph is reported once, so the iterations are the graphs and the collisions (two
 * operations that read one source, which is no execution).
 */
public class MpAtomicAgentTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** A shared cell; its initializer is a write by the creating process. */
    static final class Cell {
        int x = 0;
    }

    /**
     * A ticket.
     *
     * @param n its number
     */
    record Ticket(int n) implements MpMessage {}

    /** The model asyn, not read as a static field (which one process only may read). */
    private static CommunicationModel asyn() {
        return CommunicationModel.valueOf("ASYN");
    }

    /** Runs a program, checks its number of graphs and that each was reported once. */
    private static MustStrategy graphs(int expected, String name, Runnable body) throws Exception {
        assertEquals("true", System.getProperty("jmc.agent.readValues"), "this class needs the agent's readValues");
        MustStrategy s = MustStrategy.create(1L, REPORT_PATH);
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                .numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L).reportPath(REPORT_PATH).build())
                .check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(body)));
        assertTrue(s.exhausted());
        assertEquals(expected, s.distinctCompleteGraphs());
        assertEquals(0, s.distinctBlockedGraphs());
        assertEquals(expected + s.collisions(), s.iterations());
        return s;
    }

    private static void both(Runnable a, Runnable b) {
        MpProcess.Handle ha = MpProcess.spawn("a", a::run);
        MpProcess.Handle hb = MpProcess.spawn("b", b::run);
        ha.await();
        hb.await();
    }

    /** One graph per order; getAndIncrement returns the old value, incrementAndGet the new one; none is lost. */
    @Test
    void twoIncrements_noneIsLost() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(2, "atomic-increments", () -> {
            AtomicInteger x = new AtomicInteger(0);
            int[] r = new int[2];
            both(() -> r[0] = x.getAndIncrement(), () -> r[1] = x.incrementAndGet());
            seen.add(r[0] + "," + r[1] + "," + x.get());
        });
        assertEquals(Set.of("0,2,2", "1,1,2"), new TreeSet<>(seen));
    }

    /** From 1: addAndGet(5) returns the new value (6 or 9), getAndAdd(3) the old one (6 or 1); 9 at the end. */
    @Test
    void addAndGet_returnsTheNewValue_getAndAddTheOld() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(2, "atomic-add", () -> {
            AtomicInteger x = new AtomicInteger(1);
            int[] r = new int[2];
            both(() -> r[0] = x.addAndGet(5), () -> r[1] = x.getAndAdd(3));
            seen.add(r[0] + "," + r[1] + "," + x.get());
        });
        assertEquals(Set.of("6,6,9", "9,1,9"), new TreeSet<>(seen));
    }

    /** Two compare-and-sets expecting 0: the first succeeds, the second reads its write and fails. */
    @Test
    void twoCompareAndSets_oneSucceeds() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(2, "atomic-cas", () -> {
            AtomicInteger x = new AtomicInteger(0);
            boolean[] r = new boolean[2];
            both(() -> r[0] = x.compareAndSet(0, 1), () -> r[1] = x.compareAndSet(0, 2));
            seen.add(r[0] + "," + r[1] + "," + x.get());
        });
        assertEquals(Set.of("true,false,1", "false,true,2"), new TreeSet<>(seen));
    }

    /** A set lies before a compare-and-set, which then fails, or after it, never inside: 5 at the end. */
    @Test
    void setIsNotInsideCompareAndSet() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(2, "atomic-cas-set", () -> {
            AtomicInteger x = new AtomicInteger(0);
            boolean[] r = new boolean[1];
            both(() -> r[0] = x.compareAndSet(0, 1), () -> x.set(5));
            seen.add(r[0] + "," + x.get());
        });
        assertEquals(Set.of("true,5", "false,5"), new TreeSet<>(seen));
    }

    /**
     * An increment written as a get and a set is not atomic: both read 0 (two coherence orders) or one reads the
     * other's write (two orders): 4 graphs, and an update may be lost.
     */
    @Test
    void getThenSet_isNotAtomic() throws Exception {
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        graphs(4, "atomic-get-set", () -> {
            AtomicInteger x = new AtomicInteger(0);
            both(() -> x.set(x.get() + 1), () -> x.set(x.get() + 1));
            seen.add(x.get());
        });
        assertEquals(Set.of(1, 2), new TreeSet<>(seen));
    }

    /** Three increments: one graph per order, each process gets another ticket. */
    @Test
    void threeIncrements_sixOrders() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(6, "atomic-three", () -> {
            AtomicLong x = new AtomicLong(0);
            long[] r = new long[3];
            MpProcess.Handle a = MpProcess.spawn("a", () -> r[0] = x.getAndIncrement());
            MpProcess.Handle b = MpProcess.spawn("b", () -> r[1] = x.getAndIncrement());
            MpProcess.Handle c = MpProcess.spawn("c", () -> r[2] = x.getAndIncrement());
            a.await();
            b.await();
            c.await();
            seen.add("" + r[0] + r[1] + r[2] + x.get());
        });
        assertEquals(Set.of("0123", "0213", "1023", "1203", "2013", "2103"), new TreeSet<>(seen));
    }

    /** Two exchanges of a reference: each order once, the first gets the initial object. */
    @Test
    void referenceGetAndSet_twoOrders() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(2, "atomic-reference", () -> {
            AtomicReference<String> x = new AtomicReference<>("init");
            String[] r = new String[2];
            both(() -> r[0] = x.getAndSet("one"), () -> r[1] = x.getAndSet("two"));
            seen.add(r[0] + "," + r[1] + "," + x.get());
        });
        assertEquals(Set.of("init,one,two", "two,init,one"), new TreeSet<>(seen));
    }

    /**
     * a writes a plain field, then sets a flag by compare-and-set; b reads the flag and, if set, the field: the flag
     * is not set (the field is not read), or it is set and the field is 1: 2 graphs.
     */
    @Test
    void compareAndSet_publishesAPlainField() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(2, "atomic-publish", () -> {
            Cell c = new Cell();
            AtomicBoolean flag = new AtomicBoolean(false);
            both(() -> {
                c.x = 1;
                flag.compareAndSet(false, true);
            }, () -> seen.add(flag.get() ? "set " + c.x : "not set"));
        });
        assertEquals(Set.of("set 1", "not set"), new TreeSet<>(seen));
    }

    /**
     * a and b take a ticket and send it to r, which receives twice (asyn): two orders of the increments and two
     * orders of the receives: 4 graphs.
     */
    @Test
    void ticketsSentAsMessages_fourGraphs() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        graphs(4, "atomic-tickets", () -> {
            AtomicInteger x = new AtomicInteger(0);
            MpProcess.Pending pr = MpProcess.create("r");
            MpProcess.Handle r = pr.start(() -> {
                int p = ((Ticket) Channel.recv(asyn(), m -> m instanceof Ticket)).n();
                int q = ((Ticket) Channel.recv(asyn(), m -> m instanceof Ticket)).n();
                seen.add(p + "" + q);
            });
            both(() -> Channel.send(asyn(), pr.tid(), new Ticket(x.getAndIncrement())),
                    () -> Channel.send(asyn(), pr.tid(), new Ticket(x.getAndIncrement())));
            r.await();
        });
        assertEquals(Set.of("01", "10"), new TreeSet<>(seen));
    }

    /**
     * A collision while a process is created but not started: a, b and w are created in this order; main starts a and
     * b (increments), awaits both, then starts w (a write). Two orders of the increments, w's write last in both by the
     * joins: 2 graphs, and the iteration that ends at the collision, where w was never started, is no failure.
     */
    @Test
    void collisionBeforeAProcessIsStarted_isNoFailure() throws Exception {
        MustStrategy s = graphs(2, "atomic-late-start", () -> {
            AtomicInteger x = new AtomicInteger(0);
            MpProcess.Pending pa = MpProcess.create("a");
            MpProcess.Pending pb = MpProcess.create("b");
            MpProcess.Pending pw = MpProcess.create("w");
            MpProcess.Handle a = pa.start(x::getAndIncrement);
            MpProcess.Handle b = pb.start(x::getAndIncrement);
            a.await();
            b.await();
            pw.start(() -> x.set(7)).await();
        });
        assertTrue(s.collisions() > 0, "no iteration ended at a collision");
    }

    /**
     * A check in a finally block that fails only when its operation was cut off by a collision is no failure: the
     * increments of a and b always complete in an execution of the program.
     */
    @Test
    void checkThatFailsOnlyAtACollision_isNoFailure() throws Exception {
        MustStrategy s = graphs(2, "atomic-finally", () -> {
            AtomicInteger x = new AtomicInteger(0);
            Runnable body = () -> {
                boolean done = false;
                try {
                    x.getAndIncrement();
                    done = true;
                } finally {
                    JmcAssert.check(done, "the increment did not complete");
                }
            };
            both(body, body);
        });
        assertTrue(s.collisions() > 0, "no iteration ended at a collision");
    }

    /**
     * The same with a symbolic condition, which {@code must} refuses in an execution of the program: here only an
     * operation that a collision has cut off is followed by one.
     */
    @Test
    void symbolicConditionOnlyAtACollision_isIgnored() throws Exception {
        Set<String> cutOff = new ConcurrentSkipListSet<>();
        MustStrategy s = graphs(2, "atomic-finally-symbolic", () -> {
            AtomicInteger x = new AtomicInteger(0);
            Runnable body = () -> {
                boolean done = false;
                try {
                    x.getAndIncrement();
                    done = true;
                } finally {
                    if (!done) {
                        cutOff.add("cut off");
                        Symbolic.eval(SymInt.variable("x").lt(0));
                    }
                }
            };
            both(body, body);
        });
        assertTrue(s.collisions() > 0, "no iteration ended at a collision");
        assertTrue(!cutOff.isEmpty(), "no condition was evaluated after a collision");
    }

    /** The same on main: a collision cuts off its awaits, which complete in both executions. */
    @Test
    void checkOfMainThatFailsOnlyAtACollision_isNoFailure() throws Exception {
        MustStrategy s = graphs(2, "atomic-finally-main", () -> {
            AtomicInteger x = new AtomicInteger(0);
            boolean done = false;
            try {
                both(x::getAndIncrement, x::getAndIncrement);
                done = true;
            } finally {
                JmcAssert.check(done, "main did not complete");
            }
        });
        assertTrue(s.collisions() > 0, "no iteration ended at a collision");
    }

    /**
     * A check of main that fails in one execution only is reported, also with collisions around: it holds in the first
     * execution explored (a before b), and fails if b takes the first ticket.
     */
    @Test
    void checkOfMainThatFailsInAnExecution_isReported() {
        Set<String> passed = new ConcurrentSkipListSet<>();
        Exception e = assertThrows(Exception.class, () -> graphs(2, "atomic-main-fails", () -> {
            AtomicInteger x = new AtomicInteger(0);
            int[] r = new int[2];
            both(() -> r[0] = x.getAndIncrement(), () -> r[1] = x.getAndIncrement());
            JmcAssert.check(r[0] == 0, "b was first");
            passed.add(r[0] + "," + r[1]);
        }));
        assertTrue(e.getMessage().contains("b was first"), e.getMessage());
        assertEquals(Set.of("0,1"), new TreeSet<>(passed), "the execution in which the check holds is explored first");
    }
}
