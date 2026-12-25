package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * The gate, the latch and the certificate of a cutoff run, without a run (DESIGN-A.md 4.2; 10.4 R7 and R9). Expected
 * results from the text of 4.2: a callback enters only while the state is OPEN; {@code close()} is final; the state and
 * the count are one atomic word, so once the gate was closed and empty nobody is inside any more. SAFE needs every
 * field of the certificate: with any subset of them false the verdict is UNKNOWN(INCOMPLETE) and names exactly the
 * false ones.
 */
class LifecycleGateTest {

    @Test
    void gate_entersOnlyWhileOpen() {
        CallbackGate g = new CallbackGate();
        assertFalse(g.enter(), "a new gate");
        g.open();
        assertTrue(g.enter(), "an open gate");
        assertTrue(g.enter(), "an open gate, twice");
        assertEquals(2, g.inside());
        g.close();
        assertFalse(g.enter(), "a closed gate");
        assertFalse(g.isClosedAndEmpty(), "two are inside");
        g.leave();
        assertFalse(g.isClosedAndEmpty(), "one is inside");
        g.leave();
        assertTrue(g.isClosedAndEmpty(), "all have left");
        g.open();
        assertFalse(g.isOpen(), "closed for ever");
        assertFalse(g.enter(), "closed for ever");
        assertTrue(g.isClosedAndEmpty(), "a refused callback leaves no trace");
    }

    @Test
    void gate_closedBeforeOpened_staysClosed() {
        CallbackGate g = new CallbackGate();
        g.close();
        g.open();
        assertFalse(g.enter());
        assertTrue(g.isClosedAndEmpty());
    }

    /** Eight threads enter and leave while the gate is closed, 300 times: nobody is inside after "closed and empty". */
    @Test
    void gate_closeAgainstEntering() throws Exception {
        for (int round = 0; round < 300; round++) {
            CallbackGate g = new CallbackGate();
            g.open();
            AtomicBoolean empty = new AtomicBoolean();
            AtomicInteger late = new AtomicInteger();
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                Thread t = new Thread(() -> {
                    while (g.enter()) {
                        try {
                            if (empty.get()) {
                                late.incrementAndGet();
                            }
                        } finally {
                            g.leave();
                        }
                    }
                });
                t.setDaemon(true);
                threads.add(t);
                t.start();
            }
            g.close();
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (!g.isClosedAndEmpty()) {
                assertTrue(System.nanoTime() - deadline < 0, "the closed gate does not become empty");
                Thread.onSpinWait();
            }
            empty.set(true);
            for (Thread t : threads) {
                t.join(10_000);
                assertFalse(t.isAlive(), "a refused callback goes on");
            }
            assertEquals(0, late.get(), "callbacks inside a closed and empty gate");
            assertTrue(g.isClosedAndEmpty());
        }
    }

    /**
     * The first latch wins (4.2, (a)): of four threads that latch at the same moment exactly one is told that it did,
     * and its verdict stays. Nothing can hold a thread inside {@code latch}, so no order is forced: a correct latch
     * passes always, one that tests and then sets fails with a probability that grows with the rounds.
     */
    @Test
    void latch_firstWins_underContention() throws Exception {
        int rounds = 50_000;
        int n = 4;
        AtomicReferenceArray<RunControl> controls = new AtomicReferenceArray<>(rounds);
        AtomicIntegerArray winners = new AtomicIntegerArray(rounds);
        AtomicReferenceArray<Verdict> won = new AtomicReferenceArray<>(rounds);
        AtomicInteger arrived = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long process = i + 2;
            Thread t = new Thread(() -> {
                for (int r = 0; r < rounds; r++) {
                    controls.compareAndSet(r, null, new RunControl(CutoffRun.Options.defaults(), false));
                    RunControl control = controls.get(r);
                    Verdict mine = Verdict.unsafe(process, "round " + r);
                    arrived.incrementAndGet();
                    for (int spins = 1; arrived.get() < (r + 1) * n; spins++) {
                        if (spins % 1_000 == 0) {
                            Thread.yield();
                        } else {
                            Thread.onSpinWait();
                        }
                    }
                    if (control.latch(mine)) {
                        winners.incrementAndGet(r);
                        won.set(r, mine);
                    }
                }
            });
            t.setDaemon(true);
            threads.add(t);
            t.start();
        }
        long deadline = System.nanoTime() + 120_000_000_000L;
        for (Thread t : threads) {
            t.join(Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
            assertFalse(t.isAlive(), "the rounds do not end");
        }
        for (int r = 0; r < rounds; r++) {
            assertEquals(1, winners.get(r), "threads told that they latched first, round " + r);
            assertSame(won.get(r), controls.get(r).verdict(), "the first verdict stays, round " + r);
        }
    }

    @Test
    void certificate_everyFieldIsNeeded() {
        List<String> names = List.of("initialised", "itemInProgress", "exhausted", "completion", "gate", "threads",
                "processes", "strategy");
        for (int bits = 0; bits < 256; bits++) {
            boolean[] f = new boolean[8];
            List<String> missing = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                f[i] = (bits >> i & 1) == 1;
                if (!f[i]) {
                    missing.add(names.get(i));
                }
            }
            CutoffRun.Certificate c = new CutoffRun.Certificate(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7]);
            assertEquals(missing, c.missing());
            Verdict v = CutoffRun.decide(c, null);
            assertEquals(missing.isEmpty() ? Verdict.Kind.SAFE : Verdict.Kind.UNKNOWN, v.kind(), "missing " + missing);
            assertEquals(missing.isEmpty() ? null : Verdict.Reason.INCOMPLETE, v.reason());
        }
    }
}
