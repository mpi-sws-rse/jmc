package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.solver.ProverState;
import org.mpi_sws.jmc.solver.SolverUtil;
import org.mpi_sws.jmc.solver.incremental.IncrementalSolver;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Two checks with a solver in one JVM: what the first leaves must not change the second.
 *
 * <p>The program evaluates {@code u == 42} once, for a symbolic integer u. Both results are
 * possible, so a check of it has two executions.
 */
@JmcIgnoreInstrumentation
public class SolverStateBetweenChecksTest {

    /** Evaluates {@code u == 42} for a new symbolic integer u of the given name. */
    private static boolean compare(String name) {
        SymbolicInteger u = new SymbolicInteger(name);
        return new SymbolicFormula().evaluate(new ArithmeticFormula().eq(u, 42));
    }

    /** Checks the program, which passes each result to then; returns the error or null. */
    private static Throwable check(String name, Consumer<Boolean> then) throws Exception {
        return check(name, "z3", () -> then.accept(compare(name)));
    }

    /** Checks a program under trust with the given solver; returns the error or null. */
    private static Throwable check(
            String name, String solver, JmcFunctionalTestTarget.Target program) throws Exception {
        return run(builder().strategyType("trust").solver(solver), name, program);
    }

    /** The settings that all checks share. */
    private static JmcCheckerConfiguration.Builder builder() throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                .seed(1L)
                .numIterations(100)
                .reportPath(Files.createTempDirectory("jmc-solver-state").toString())
                .debug(false);
    }

    /** Checks a program with the given settings; returns the error or null. */
    private static Throwable run(
            JmcCheckerConfiguration.Builder settings,
            String name,
            JmcFunctionalTestTarget.Target program)
            throws Exception {
        JmcCheckerConfiguration config = settings.build();
        try {
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(name, program));
            return null;
        } catch (Throwable e) {
            return e;
        }
    }

    /** Whether a message in the chain of causes contains the text. */
    private static boolean mentions(Throwable error, String text) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e.getMessage() != null && e.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }

    /** A check that fails in its first execution; returns the result of the evaluation there. */
    private static boolean failingCheck(String name) throws Exception {
        List<Boolean> seen = new ArrayList<>();
        Throwable error =
                check(
                        name,
                        b -> {
                            seen.add(b);
                            JmcAssert.check(false, "fails in every execution");
                        });
        assertNotNull(error, "the first check must fail");
        assertTrue(mentions(error, "fails in every execution"), "another error: " + error);
        return seen.get(0);
    }

    /** Alone, the program has two executions, one per result. */
    @Test
    public void bothResultsInOneCheck() throws Exception {
        List<Boolean> seen = new ArrayList<>();
        Throwable error = check("alone", seen::add);
        assertEquals(null, error);
        assertEquals(List.of(false, true), seen.stream().sorted().toList());
    }

    /** After a failed check of the same program there are still two executions. */
    @Test
    public void bothResultsAfterAFailedCheck() throws Exception {
        failingCheck("both");
        List<Boolean> seen = new ArrayList<>();
        Throwable error = check("both", seen::add);
        assertEquals(null, error);
        assertEquals(List.of(false, true), seen.stream().sorted().toList());
    }

    /** After a failed check, an assertion that one of the two results violates still fails. */
    @Test
    public void violationAfterAFailedCheck() throws Exception {
        boolean first = failingCheck("violation");
        List<Boolean> seen = new ArrayList<>();
        Throwable error =
                check(
                        "violation",
                        b -> {
                            seen.add(b);
                            JmcAssert.check(b == first, "the other result");
                        });
        assertNotNull(error, "the result " + !first + " violates the assertion");
        assertTrue(mentions(error, "the other result"), "another error: " + error);
        assertTrue(seen.contains(!first), "the other result was not explored: " + seen);
    }

    /** Also after a check that explored everything, the program has two executions. */
    @Test
    public void bothResultsAfterACompletedCheck() throws Exception {
        assertEquals(null, check("again", b -> {}));
        List<Boolean> seen = new ArrayList<>();
        assertEquals(null, check("again", seen::add));
        assertEquals(List.of(false, true), seen.stream().sorted().toList());
    }

    /** The solver is emptied when a check starts, not when its strategy is created. */
    @Test
    public void strategyCreatedBeforeAFailedCheck() throws Exception {
        TrustStrategy early =
                new TrustStrategy(
                        1L,
                        TrustStrategy.SchedulingPolicy.FIFO,
                        false,
                        Files.createTempDirectory("jmc-solver-state").toString(),
                        "z3");
        failingCheck("early");
        List<Boolean> seen = new ArrayList<>();
        Throwable error =
                run(
                        builder().strategyConstructor(c -> early),
                        "early",
                        () -> seen.add(compare("early")));
        assertEquals(null, error);
        assertEquals(List.of(false, true), seen.stream().sorted().toList());
    }

    /** A formula of an earlier check is refused, not evaluated against nothing. */
    @Test
    public void formulaOfAnEarlierCheck() throws Exception {
        List<JmcBooleanFormula> kept = new ArrayList<>();
        assertEquals(
                null,
                check(
                        "kept",
                        "z3",
                        () ->
                                kept.add(
                                        new ArithmeticFormula()
                                                .eq(new SymbolicInteger("kept"), 42))));
        List<Boolean> seen = new ArrayList<>();
        Throwable error =
                check("kept", "z3", () -> seen.add(new SymbolicFormula().evaluate(kept.get(0))));
        assertNotNull(error, "the formula was evaluated: " + seen);
        assertTrue(
                mentions(error, "in a later check than the one that created it"),
                "another error: " + error);
    }

    /** The start of a check empties all provers, not only the active one. */
    @Test
    public void allProversAreEmptied() throws Exception {
        List<Integer> sizes = new ArrayList<>();
        Throwable error =
                run(
                        builder().strategyConstructor(c -> new OneExecution()).numIterations(1),
                        "provers",
                        () -> {
                            IncrementalSolver solver = SolverUtil.getIncrementalSolver();
                            compare("first");
                            sizes.add(solver.size());
                            ProverState second = solver.createNewProver();
                            solver.setProver(second, solver.registerNewProver(second));
                            compare("second");
                            sizes.add(solver.size());
                        });
        assertEquals(null, error);
        assertEquals(List.of(1, 1), sizes);
        IncrementalSolver solver = SolverUtil.getIncrementalSolver();
        assertNotNull(solver.findProverState(2));

        assertEquals(null, check("empty", "off", () -> {}));

        assertEquals(1, solver.getProverId());
        assertEquals(1, solver.getLastProverId());
        assertEquals(null, solver.findProverState(2));
        assertTrue(solver.isFreshProver());
        assertEquals(0, solver.size());
        assertTrue(solver.getSymIntVariableMap().isEmpty());
        // The other prover is free now and is handed out again.
        ProverState reused = solver.createNewProver();
        solver.setProver(reused, solver.registerNewProver(reused));
        assertEquals(0, solver.size());
        assertTrue(solver.getSymIntVariableMap().isEmpty());
    }

    /** A random check after a trust check with a solver behaves as it does alone: it has none. */
    @Test
    public void randomAfterACheckWithASolver() throws Exception {
        assertEquals(null, check("random", b -> {}));
        List<Object> solvers = new ArrayList<>();
        List<Boolean> seen = new ArrayList<>();
        Throwable error =
                run(
                        builder().strategyType("random").numIterations(3),
                        "random",
                        () -> {
                            solvers.add(SolverUtil.getSolver());
                            seen.add(compare("random"));
                        });
        assertEquals(Collections.singletonList(null), solvers);
        assertNotNull(error, "the formula was evaluated: " + seen);
        assertTrue(mentions(error, "There is no current symbolic solver"), "another: " + error);
    }

    /** A trust check without a solver does not see the solver of the check before it. */
    @Test
    public void noSolverAfterACheckWithOne() throws Exception {
        assertEquals(null, check("with", b -> {}));
        List<Object> seen = new ArrayList<>();
        assertEquals(null, check("without", "off", () -> seen.add(SolverUtil.getSolver())));
        assertEquals(Collections.singletonList(null), seen);
    }

    /** Does not look for another execution, for which the program would have to give the first prover back. */
    @JmcIgnoreInstrumentation
    private static final class OneExecution extends TrustStrategy {
        OneExecution() {
            super(1L, SchedulingPolicy.FIFO, false, "build/test-results/jmc-report", false, "z3");
        }

        @Override
        public boolean hasUnexplored() {
            return false;
        }
    }
}
