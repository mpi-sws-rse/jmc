package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.only;
import static org.mpi_sws.jmc.strategies.must.S2Support.p2;
import static org.mpi_sws.jmc.strategies.must.S2Support.start;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.S2Support.within;

import com.microsoft.z3.Native;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.solver.SymbolicSolver;
import org.mpi_sws.jmc.solver.SymbolicSolverSingletonFactory;
import org.mpi_sws.jmc.solver.incremental.IncrementalSolver;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Tests 45 to 47: the solver of {@code trust} in the same JVM. */
@ExtendWith(S2Support.Clean.class)
class S2LegacyTest {

    @TempDir
    Path report;

    /** The outcomes of the last run. */
    private final List<String> trace = new ArrayList<>();
    /** The limits that the last check has noted. */
    private List<String> limits;
    /** Whether the thread "s2-caller" goes on beside the check. */
    private boolean beside;

    /** Three executions each: tt, tf, ff for {@code x > 0; x > 1} and tf, ft, ff for {@code x > 0; x < 0}. */
    private void legacy() throws Exception {
        legacy(false, Set.of("tt", "tf", "ff"));
        legacy(true, Set.of("tf", "ft", "ff"));
    }

    private void legacy(boolean opposite, Set<String> expected) throws Exception {
        trace.clear();
        assertEquals(3, legacy(opposite), trace.toString());
        assertEquals(expected, Set.copyOf(trace));
        if (beside) {
            // no unlimited result: the check passes under this limit only
            assertEquals(1, limits.size(), limits.toString());
            assertTrue(limits.get(0).startsWith("a thread that JMC does not control could still run at the end of the"
                    + " check (java.lang.Thread \"s2-caller\"") && limits.get(0).endsWith(
                    "; the system property jmc.threads.vouched says that this does not matter"), limits.toString());
        } else {
            assertEquals(List.of(), limits);
        }
    }

    private int legacy(boolean opposite) throws Exception {
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder().strategyType("trust").solver("z3")
                .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO).seed(42L).numIterations(20)
                .reportPath(report.toString()).build();
        JmcModelCheckerReport r = new JmcModelChecker(config).check(new JmcFunctionalTestTarget("s2-legacy", () -> {
            SymbolicInteger x = new SymbolicInteger("x");
            ArithmeticFormula f = new ArithmeticFormula();
            boolean a = new SymbolicFormula().evaluate(f.gt(x, 0));
            boolean b = new SymbolicFormula().evaluate(opposite ? f.lt(x, 0) : f.gt(x, 1));
            trace.add((a ? "t" : "f") + (b ? "t" : "f"));
        }));
        limits = r.getLimits();
        return r.getTotalIterations();
    }

    /** Tests 1, 2, 12 and 17. */
    private static void questions(PathSolver p) {
        SymInt x = v("x");
        SymInt y = v("y");
        p.reset(S2Support.TRUE, List.of());
        assertEquals(new Branches(SAT, UNSAT), p.branches(x.lt(x.plus(1))));
        only(p, x.times(2).eq(n(p2(63).add(big(2)))), "x", 4611686018427387905L);
        p.reset(S2Support.TRUE, list(x.gt(0)));
        assertEquals(new Branches(SAT, SAT), p.branches(x.gt(1)));
        assertEquals(new Branches(UNSAT, SAT), p.branches(x.lt(0)));
        p.reset(S2Support.TRUE, list(x.plus(y).le(10), x.minus(y).le(4)));
        assertEquals(PathSolver.Validity.VALID, p.entails(x.le(7)));
        assertEquals(PathSolver.Validity.INVALID, p.entails(x.le(6)));
    }

    private static void questions() {
        try (PathSolver p = new PathSolver(JmcRefusal::ownThread)) {
            questions(p);
        }
    }

    /** The reference; to be compared with the runs beside a path solver. */
    @Test
    void t45a_legacyAlone() throws Exception {
        for (int i = 0; i < 20; i++) {
            legacy();
        }
    }

    @Test
    void t45b_oneAfterTheOther() throws Exception {
        questions();
        legacy();
        questions();
        legacy();
        try (PathSolver p = new PathSolver(JmcRefusal::ownThread)) {
            questions(p);
            legacy();
            questions(p);
        }
        legacy();
    }

    /**
     * 50 rounds while another thread asks a path solver, and then its end. That thread goes on during each check, which
     * is what is tested. It has nothing to do with the program of the check, so the test vouches for it, as a user can.
     * The thread of the solver is named to JMC by its owner, as the strategy does it.
     */
    private void beside(AtomicBoolean end) throws Exception {
        String before = System.setProperty("jmc.threads.vouched", "s2-caller");
        beside = true;
        try {
            for (int i = 0; i < 50; i++) {
                legacy();
            }
        } finally {
            beside = false;
            end.set(true);
            if (before == null) {
                System.clearProperty("jmc.threads.vouched");
            } else {
                System.setProperty("jmc.threads.vouched", before);
            }
        }
    }

    @Test
    void t45c_atTheSameTime() throws Exception {
        AtomicBoolean end = new AtomicBoolean();
        CompletableFuture<Integer> other = start(() -> {
            int rounds = 0;
            for (; !end.get() || rounds < 50; rounds++) {
                questions();
            }
            return rounds;
        });
        beside(end);
        System.out.println("ROUNDS " + within(120, other));
    }

    /** As t45c, but nobody vouches for the thread: JMC refuses the check, after the same executions. */
    @Test
    void t45e_atTheSameTime_withoutTheProperty_isRefused() throws Exception {
        AtomicBoolean end = new AtomicBoolean();
        CompletableFuture<Integer> other = start(() -> {
            int rounds = 0;
            for (; !end.get(); rounds++) {
                questions();
            }
            return rounds;
        });
        try {
            String text = assertThrows(JmcCheckerException.class, () -> legacy(false)).getMessage();
            assertTrue(text.startsWith("not supported: a thread that JMC does not control still runs at the end of the"
                    + " check (java.lang.Thread \"s2-caller\""), text);
            assertEquals(3, trace.size(), trace.toString());
            assertEquals(Set.of("tt", "tf", "ff"), Set.copyOf(trace));
        } finally {
            end.set(true);
        }
        within(120, other);
        legacy();
    }

    /** With time-outs, faults and replaced contexts beside it. */
    @Test
    void t45d_besideTimeOuts() throws Exception {
        AtomicBoolean end = new AtomicBoolean();
        CompletableFuture<Integer> other = start(() -> {
            int unknown = 0;
            try (PathSolver p = new PathSolver(30, 5_000, JmcRefusal::ownThread)) {
                for (int i = 0; !end.get() || i < 20; i++) {
                    unknown += p.sat(S2Support.pigeons(12, 11)) == PathSolver.Answer.UNKNOWN ? 1 : 0;
                }
            }
            return unknown;
        });
        beside(end);
        assertTrue(within(120, other) > 0);
        legacy();
    }

    @Test
    void t46_theSingletonIsNotUsed() throws Exception {
        SymbolicSolver before = SymbolicSolverSingletonFactory.getSolver();
        questions();
        assertSame(before, SymbolicSolverSingletonFactory.getSolver());
        legacy();
        SymbolicSolver legacy = SymbolicSolverSingletonFactory.getSolver();
        questions();
        try (PathSolver p = new PathSolver()) {
            assertEquals(SAT, p.sat(v("x").eq(-1)));
            assertEquals(SAT, p.sat(v("SymbolicInteger@x_1").eq(-1)));
        }
        assertSame(legacy, SymbolicSolverSingletonFactory.getSolver());
        // Its prover, which the last check left with conditions, still answers.
        ((IncrementalSolver) legacy).solveAndUpdateModel();
        legacy();
    }

    private static String parameter(String name) {
        Native.StringPtr value = new Native.StringPtr();
        assertTrue(Native.globalParamGet(name, value), name);
        return value.value;
    }

    /** JavaSMT sets these two when it creates a context, whoever asks for it. */
    private static final List<String> PARAMETERS = List.of("smt.random_seed", "model.compact");

    private static List<String> parameters() {
        return PARAMETERS.stream().map(S2LegacyTest::parameter).toList();
    }

    @Test
    void t47a_theGlobalParametersOfZ3StayAsTheLegacySolverSetsThem() throws Exception {
        legacy();
        List<String> before = parameters();
        try (PathSolver p = new PathSolver()) {
            assertEquals(before, parameters());
            questions(p);
            p.injectUnknown(0);
            p.sat();
            questions(p);
            assertEquals(before, parameters());
        }
        assertEquals(before, parameters());
        System.out.println("PARAMETERS " + PARAMETERS + " " + before);
    }

    /** Documents an influence: a value that somebody else has set is overwritten, as by every context of JavaSMT. */
    @Test
    void t47b_knownInfluence_aSeedSetByOthersIsOverwritten() throws Exception {
        legacy();
        String usual = parameter("smt.random_seed");
        Native.globalParamSet("smt.random_seed", "7");
        try {
            assertEquals("7", parameter("smt.random_seed"));
            questions();
            assertEquals(usual, parameter("smt.random_seed"));
        } finally {
            Native.globalParamSet("smt.random_seed", usual);
        }
    }

    /** Expected by S2-TESTS.md 47 for all properties. */
    @Test
    void t47c_systemProperties() {
        Properties before = (Properties) System.getProperties().clone();
        questions();
        // as built: JavaSMT sets one property, also for the legacy solver
        assertTrue(Set.of(S2Support.JAVASMT_PROPERTY).containsAll(S2Support.changed(before)),
                S2Support.changed(before).toString());
        System.out.println("PROPERTIES changed: " + S2Support.changed(before));
    }
}
