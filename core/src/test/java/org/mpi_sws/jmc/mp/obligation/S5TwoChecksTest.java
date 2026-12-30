package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Two runner calls from two threads in one JVM: S5-TESTS.md 18 (RR4). */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S5TwoChecksTest {

    private static final class Fails extends S5Loop {
        Fails() {
            super("wrong");
        }

        @Override
        protected int number() {
            return 1;
        }
    }

    private static final class IsRefused extends S5Loop {
        @Override
        protected int number() {
            try {
                JmcRefusal.refuse("a call named s5");
            } catch (RuntimeException e) {
                // A program can do this.
            }
            return 0;
        }
    }

    /** The answer, or what the call threw; both must be what the call gives alone, or a loud refusal. */
    private static String answer(StateMachine m) {
        try {
            Report r = S5ScanTest.run(m, 3);
            return r.answer().name() + (r.answer() == Answer.UNSUPPORTED || r.answer() == Answer.INTERNAL_ERROR
                    ? " " + r.results().get(0).reason() : "");
        } catch (RuntimeException | Error e) {
            return "thrown " + e;
        }
    }

    private static void together(String what, Supplier<StateMachine> a, String alone,
            Supplier<StateMachine> b, String otherAlone) throws Exception {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 20; i++) {
            CyclicBarrier begin = new CyclicBarrier(2);
            String[] got = new String[2];
            Thread[] t = new Thread[2];
            List<Supplier<StateMachine>> machines = List.of(a, b);
            for (int k = 0; k < 2; k++) {
                int me = k;
                t[k] = new Thread(() -> {
                    StateMachine m = machines.get(me).get();
                    try {
                        begin.await();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                    got[me] = answer(m);
                });
                t[k].setDaemon(true);
                t[k].start();
            }
            for (Thread x : t) {
                x.join();
            }
            for (String g : got) {
                n.merge(g.length() > 160 ? g.substring(0, 160) : g, 1, Integer::sum);
            }
            check(what, i, got[0], alone);
            check(what, i, got[1], otherAlone);
        }
        System.out.println("S5 RATE RR4 " + what + " runs=20: " + n);
        assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", answer(new S5ScanPrograms.Clean()), "afterwards");
    }

    private static void check(String what, int round, String got, String alone) {
        boolean same = got.startsWith(alone);
        boolean loud = !got.startsWith("PROVED") && !got.startsWith("FAILED")
                && (got.contains("this JVM already runs a check")
                        // The other one was refused while this one ran.
                        || got.startsWith("UNSUPPORTED a proof would hold only under a limit: the thread \"Thread-")
                                && got.contains("\" tried to run obligations during this check"));
        if (!same && !loud) {
            System.out.println("S5 RATE RR4 " + what + ", round " + round + ": " + got + " instead of " + alone);
        }
        assertEquals(true, same || loud, what + ", round " + round + ": " + got + " instead of " + alone);
    }

    @Test
    void rr4_provedAndFailed() throws Exception {
        together("clean and wrong", S5ScanPrograms.Clean::new, "PROVED_UNDER_THE_ASSUMPTIONS", Fails::new, "FAILED");
    }

    @Test
    void rr4_provedAndRefused() throws Exception {
        together("clean and refused", S5ScanPrograms.Clean::new, "PROVED_UNDER_THE_ASSUMPTIONS", IsRefused::new, "UNSUPPORTED");
    }

    @Test
    void rr4_failedAndRefused() throws Exception {
        together("wrong and refused", Fails::new, "FAILED", IsRefused::new, "UNSUPPORTED");
    }
}
