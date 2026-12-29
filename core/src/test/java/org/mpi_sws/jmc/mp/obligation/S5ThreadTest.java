package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Threads that a transition starts or uses: S5-TESTS.md 14 (RF7, RF7b). In a class of their own, because the scan
 * takes all lambdas of a class with the same interface together. The runs are without the scan, to test what the runs
 * themselves detect; the last test is with it.
 */
class S5ThreadTest {

    private static void refuse(boolean caught) {
        try {
            JmcRefusal.refuse("a call named s5");
        } catch (RuntimeException | Error e) {
            if (!caught) {
                throw e;
            }
        }
    }

    /** A known gap of the checker (S1LatchTest): a plain thread refuses after the last iteration. */
    @Test
    void rf7_afterTheEnd() throws InterruptedException {
        for (int ms : new int[] {0, 1, 5, 20, 100, 400}) {
            Map<String, Integer> n = new TreeMap<>();
            for (int i = 0; i < 20; i++) {
                AtomicInteger threads = new AtomicInteger();
                Report r = run(cand("RF7 " + ms, proc("P", st("p"), s -> COIN, (s, a) -> {
                    threads.incrementAndGet();
                    Thread t = new Thread(() -> {
                        try {
                            Thread.sleep(ms);
                            refuse(true);
                        } catch (InterruptedException e) {
                            // Ends.
                        } finally {
                            threads.decrementAndGet();
                        }
                    });
                    t.setDaemon(true);
                    t.start();
                    return s;
                })).templates(tmpl("a", st("p"))), 1, o -> o.scanCode = false);
                n.merge(r.answer().name(), 1, Integer::sum);
                assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), "after " + ms + " ms: " + r);
                for (String line : r.toString().split("\\R")) {
                    assertTrue(!line.contains("PROVED") || line.contains("assuming"), line);
                }
                while (threads.get() > 0) {
                    Thread.sleep(5);
                }
            }
            System.out.println("S5 RATE RF7 refusal after " + ms + " ms, runs=20: " + n);
        }
    }

    /** As rf7, but the work goes to a pool that lived before the run: the text of PROVED names this limit. Recorded. */
    @Test
    void rf7b_afterTheEndInAnOlderPool() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        pool.submit(() -> { }).get();
        for (int ms : new int[] {0, 100}) {
            Map<String, Integer> n = new TreeMap<>();
            for (int i = 0; i < 20; i++) {
                Report r = run(cand("RF7b " + ms, proc("P", st("p"), s -> COIN, (s, a) -> {
                    pool.submit(() -> {
                        Thread.sleep(ms);
                        refuse(true);
                        return null;
                    });
                    return s;
                })).templates(tmpl("a", st("p"))), 1, o -> o.scanCode = false);
                n.merge(r.answer().name(), 1, Integer::sum);
                for (String line : r.toString().split("\\R")) {
                    assertTrue(!line.contains("PROVED") || line.contains("work given to an older thread"), line);
                }
                pool.submit(() -> { }).get();
                Report clean = run(cand("clean", proc("P", st("p"), s -> COIN, (s, a) -> s)).templates(
                        tmpl("a", st("p"))), 1, o -> o.scanCode = false);
                assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, clean.answer(), "after a late refusal: " + clean);
            }
            for (String answer : n.keySet()) {
                assertTrue(answer.equals(Answer.PROVED_UNDER_THE_ASSUMPTIONS.name()) || answer.equals("UNSUPPORTED"), n.toString());
            }
            assertTrue(ms == 0 || n.containsKey(Answer.PROVED_UNDER_THE_ASSUMPTIONS.name()), "seen now, the item is out of date: " + n);
            System.out.println("S5 RATE RF7b older pool, refusal after " + ms + " ms, runs=20: " + n);
        }
        pool.shutdown();
    }

    @Test
    void rf7_withTheScan() {
        Report r = run(cand("RF7 scan", proc("P", st("p"), s -> COIN, (s, a) -> {
            new Thread(() -> { }).start();
            return s;
        })).templates(tmpl("a", st("p"))), 1);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertEquals(0, r.executions(), r.toString());
        assertTrue(r.toString().contains("java.lang.Thread"), r.toString());
    }
}
