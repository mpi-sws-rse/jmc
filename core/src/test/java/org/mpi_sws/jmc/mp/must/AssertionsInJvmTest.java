package org.mpi_sws.jmc.mp.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.cli.AssertionsAsErrTest;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Summarised failed assertions under {@code must}, in this JVM: main's await of the failing process returns, an
 * invisible process's failure is counted while the visible statuses stay ordinary, the next execution does not inherit
 * a failure, and a run that does not summarise after one that did behaves as before.
 */
class AssertionsInJvmTest {

    /** Main's awaits of {@code b} that returned, over the whole run. */
    static final AtomicInteger AWAITED_B = new AtomicInteger();

    /**
     * {@code b} fails its check; {@code c} sends to {@code d} after {@code b}'s failure would be known; {@code d}
     * receives twice and so blocks. Main counts its returned await of {@code b} in {@link #AWAITED_B}, then awaits
     * the others. {@code x}, invisible, fails a check too when the argument is {@code invisible}.
     */
    public static final class Marker implements MpProgram {
        private final boolean invisible;

        /**
         * Creates the program.
         *
         * @param args {@code invisible} for the variant whose invisible process fails instead of {@code b}
         */
        public Marker(String... args) {
            this.invisible = args.length > 0 && args[0].equals("invisible");
        }

        @Override
        public void run() {
            CommunicationModel m = CommunicationModel.P2P;
            boolean inv = invisible;
            MpProcess.Handle d = MpProcess.spawn("d", () -> {
                Channel.recv(m);
                Channel.recv(m);
            });
            MpProcess.Handle c = MpProcess.spawn("c", () -> {
                Channel.send(m, d.tid(), new AssertionsAsErrTest.Value(1));
                Channel.send(m, d.tid(), new AssertionsAsErrTest.Value(2));
            });
            MpProcess.Handle b = MpProcess.spawn("b", () -> JmcAssert.check(inv, "b failed"));
            MpProcess.Handle x = MpProcess.spawn("x", () -> JmcAssert.check(!inv, "x failed"));
            b.await();
            AWAITED_B.incrementAndGet();
            x.await();
            c.await();
            d.await();
        }

        @Override
        public String programName() {
            return "marker";
        }

        @Override
        public String size() {
            return invisible ? "invisible" : "visible";
        }

        @Override
        public CommunicationModel model() {
            return CommunicationModel.P2P;
        }

        @Override
        public List<String> rolesInSpawnOrder() {
            return List.of("d", "c", "b", "x");
        }

        @Override
        public List<String> visibleRoles() {
            return List.of("d", "c", "b");
        }
    }

    private record Run(MustStrategy s, Throwable thrown) {}

    private static Run run(MpProgram p, boolean summarise) {
        String path = "build/test-results/assertions-in-jvm/" + p.getClass().getSimpleName();
        MustStrategy s = new MustStrategy(1L, path, p.rolesInSpawnOrder(), p.visibleRoles());
        s.setAssertionsAsErr(summarise);
        Throwable thrown = null;
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                    .strategyType("must")
                    .strategyConstructor(c -> s)
                    .numIterations(10000)
                    .seed(1L)
                    .reportPath(path)
                    .build();
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(p.getClass().getName(), p::run));
        } catch (Throwable t) {
            thrown = t;
        }
        return new Run(s, thrown);
    }

    private static List<Map<String, String>> statuses(MustStrategy s) {
        return s.summaries().keySet().stream().map(Summary::statuses).toList();
    }

    @Test
    void awaitOfTheFailedProcessReturns_othersRunOn() {
        AWAITED_B.set(0);
        Run r = run(new Marker(), true);
        assertNull(r.thrown(), String.valueOf(r.thrown()));
        assertTrue(r.s().exhausted());
        assertEquals(r.s().iterations(), AWAITED_B.get(), "main's await of b returned in every execution");
        assertEquals(r.s().iterations(), r.s().assertionIterations());
        assertTrue(r.s().iterations() > 0 && !statuses(r.s()).isEmpty(), "the run explored and exported");
        for (Map<String, String> st : statuses(r.s())) {
            assertEquals("err", st.get("b"), st.toString());
            assertEquals("done", st.get("c"), st.toString());
            assertEquals("done", st.get("d"), st.toString());
        }
    }

    @Test
    void invisibleProcessFails_visibleStatusesOrdinary_stillCounted() {
        Run r = run(new Marker("invisible"), true);
        assertNull(r.thrown(), String.valueOf(r.thrown()));
        assertEquals(r.s().iterations(), r.s().assertionIterations());
        assertTrue(r.s().iterations() > 0 && !statuses(r.s()).isEmpty(), "the run explored and exported");
        for (Map<String, String> st : statuses(r.s())) {
            assertEquals("done", st.get("b"), st.toString());
            assertTrue(!st.containsValue("err"), st.toString());
        }
    }

    @Test
    void laterExecutionsDoNotInheritAFailure() {
        Run r = run(new AssertionsAsErrTest.Asserts("plain"), true);
        assertNull(r.thrown(), String.valueOf(r.thrown()));
        assertEquals(1, r.s().assertionIterations());
        List<Map<String, String>> st = statuses(r.s());
        assertTrue(st.stream().anyMatch(m -> "err".equals(m.get("b"))), st.toString());
        assertTrue(st.stream().anyMatch(m -> "done".equals(m.get("b"))), st.toString());
    }

    @Test
    void summarisingThenNotSummarising_sameJvm() {
        Run on = run(new AssertionsAsErrTest.Asserts("plain"), true);
        assertNull(on.thrown(), String.valueOf(on.thrown()));
        Run off = run(new AssertionsAsErrTest.Asserts("plain"), false);
        assertNotNull(off.thrown(), "the failed check fails the run again");
        assertTrue(String.valueOf(off.thrown().getMessage()).contains("b chose 2")
                || String.valueOf(off.s().failureKind()).equals("PROCESS"), String.valueOf(off.thrown()));
        assertEquals(0, off.s().assertionIterations());
        Run again = run(new AssertionsAsErrTest.Asserts("plain"), true);
        assertNull(again.thrown(), String.valueOf(again.thrown()));
        assertEquals(1, again.s().assertionIterations());
    }
}
