package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.test.trust.SymbolicNamesUnderTrustProgram.Execution;

/**
 * Two evaluations of the same predicate on one unchanged symbolic integer have the same result in
 * every execution that trust explores. A program in which the thread that evaluates them can have
 * another task id in a replay than in the run that led to it is refused with an error.
 *
 * <p>A symbolic integer is a solver variable whose name ends with the task id of the thread that
 * creates it. When trust changes the source of a read, it keeps the solver constraints of the
 * evaluations before the read. If the replay created the integer under another name, the kept
 * constraints would say nothing about it, and the evaluation after the read would be free to differ
 * from the one before.
 *
 * <p>The executions of the first program, derived by hand: T evaluates {@code u == 42}, reads
 * {@code x}, and evaluates {@code u == 42} again. The first evaluation has two possible results.
 * The read has two possible sources, the initial value 0 and the write of 1 by R, which nothing
 * orders against T. The second evaluation repeats the result of the first. This gives 2 * 2 * 1 = 4
 * executions, each with its own outcome.
 *
 * <p>The policy is FIFO, under which R writes {@code x} before S and T run in the first execution.
 *
 * <p>Each row uses its own name for the symbolic integer. Each row prints what the checker did
 * before it compares anything, on a line that starts with {@code OBSERVED}.
 */
@JmcIgnoreInstrumentation
public class SymbolicNamesUnderTrustTest {

    /** A number of iterations that the exploration of these programs never reaches. */
    private static final int CAP = 1000;

    /** The time after which a check that has not ended fails its row. */
    private static final Duration LIMIT = Duration.ofSeconds(120);

    /** The outcomes of the programs with four executions, one per execution, sorted. */
    private static final List<String> EXPECTED =
            List.of(
                    "before=false read=0 after=false",
                    "before=false read=1 after=false",
                    "before=true read=0 after=true",
                    "before=true read=1 after=true");

    /** A part of the message with which trust refuses a program. */
    private static final String REFUSAL = "Symbolic values are not supported under trust";

    /**
     * What a check did.
     *
     * @param executions the results of the executions in which main ended, in the order in which
     *     they were explored; null for one in which the evaluating thread did not reach its end
     * @param report the report, or null if the check ended with an error
     * @param error the error that ended the check, or null
     * @param reports the directory of the reports, where a violating trace is recorded
     */
    private record Checked(
            List<Execution> executions,
            JmcModelCheckerReport report,
            Throwable error,
            Path reports) {}

    /**
     * Checks a program with trust and the solver Z3.
     *
     * @param name the row's name, also the name of the symbolic integer
     * @param program the program, applied to the name of the symbolic integer
     * @return what the check did
     */
    private static Checked check(
            String name, BiFunction<SymbolicNamesUnderTrustProgram, String, Execution> program)
            throws Exception {
        List<Execution> executions = Collections.synchronizedList(new ArrayList<>());
        Path reports = Files.createTempDirectory("jmc-symbolic-names");
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .solver("z3")
                        .seed(1L)
                        .numIterations(CAP)
                        .reportPath(reports.toString())
                        .debug(false)
                        .build();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        name,
                        () ->
                                executions.add(
                                        program.apply(
                                                new SymbolicNamesUnderTrustProgram(), name)));
        JmcModelCheckerReport completed = null;
        Throwable error = null;
        try {
            completed =
                    assertTimeoutPreemptively(
                            LIMIT,
                            () -> {
                                return new JmcModelChecker(config).check(target);
                            });
        } catch (Throwable e) {
            error = e;
        }
        List<Execution> runs;
        synchronized (executions) {
            runs = new ArrayList<>(executions);
        }
        System.out.println(
                "OBSERVED "
                        + name
                        + ": executions="
                        + (completed == null ? runs.size() : completed.getTotalIterations())
                        + " runs="
                        + runs
                        + " error="
                        + (error == null ? "none" : error.toString().replace('\n', ' ')));
        return new Checked(runs, completed, error, reports);
    }

    /** The executions in which the two evaluations differ. */
    private static List<Execution> contradictory(List<Execution> executions) {
        List<Execution> found = new ArrayList<>();
        for (Execution e : executions) {
            if (e != null && e.before() != e.after()) {
                found.add(e);
            }
        }
        return found;
    }

    /**
     * The outcomes of the executions whose evaluating thread reached its end, sorted, with
     * repetitions.
     */
    private static List<String> outcomes(List<Execution> executions) {
        List<String> found = new ArrayList<>();
        for (Execution e : executions) {
            if (e != null) {
                found.add(e.outcome());
            }
        }
        Collections.sort(found);
        return found;
    }

    /** Whether the message of the error or of one of its causes contains the text. */
    private static boolean mentions(Throwable error, String text) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e.getMessage() != null && e.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }

    /**
     * T is task 5 if R constructs T2 and writes {@code x} before S runs, as in the first execution,
     * and task 4 in every execution in which T reads 0. The check must end with the refusal, not
     * complete and not run out of time. In no execution do the two evaluations differ, and the
     * completed executions are among the four of the class comment, each at most once. How many
     * there are before the refusal is not fixed. The execution that is refused is blocked at the
     * next scheduling step, so main does not return a result for it.
     */
    @Test
    public void evaluatorWithDifferentIdsIsRefused() throws Exception {
        Checked checked =
                check("different", SymbolicNamesUnderTrustProgram::idOfTheEvaluatorDiffers);
        List<String> outcomes = outcomes(checked.executions());
        List<String> unexpected = new ArrayList<>(outcomes);
        for (String outcome : EXPECTED) {
            unexpected.remove(outcome);
        }
        assertAll(
                () ->
                        assertTrue(
                                mentions(checked.error(), REFUSAL),
                                "the check must end with the refusal, but its error is "
                                        + checked.error()),
                () ->
                        assertEquals(
                                List.of(),
                                contradictory(checked.executions()),
                                "executions in which the two evaluations differ"),
                () -> assertEquals(List.of(), unexpected, "unexpected or repeated outcomes"));
    }

    /**
     * As {@link #evaluatorWithDifferentIdsIsRefused}, but T reads {@code x} and evaluates again
     * only if its first evaluation is true, and main asserts that the two results are the same. The
     * program has three executions: the first evaluation is false; it is true and T reads 0; it is
     * true and T reads 1. The assertion holds in all of them. The check must end with the refusal
     * and must not report a violation of the assertion: no error in the chain is an assertion error
     * or says so, and no violating trace is recorded.
     */
    @Test
    public void refusalIsNotReportedAsAViolation() throws Exception {
        assertRefusedWithoutViolation(
                "asserted", SymbolicNamesUnderTrustProgram::idDiffersAndMainAsserts);
    }

    /**
     * As {@link #refusalIsNotReportedAsAViolation}, with the same three executions, but main
     * asserts in a finally block that T has stored a result. T has ended after the joins, so the
     * assertion holds in every execution. The refusal stops main by an exception before T has
     * stored a result, and the assertion then fails. That failure is a consequence of the refusal
     * and not a result about the program: the check must still end with the refusal, and report and
     * record no violation.
     */
    @Test
    public void assertionInFinallyDoesNotHideTheRefusal() throws Exception {
        List<SymbolicNamesUnderTrustProgram> programs =
                Collections.synchronizedList(new ArrayList<>());
        assertRefusedWithoutViolation(
                "finally",
                (program, name) -> {
                    programs.add(program);
                    return program.idDiffersAndMainAssertsInFinally(name);
                });
        long failed =
                programs.stream().filter(p -> p.assertedWithoutAResult.get() != null).count();
        assertEquals(1, failed, "executions in which the assertion of the finally block failed");
    }

    /**
     * Requires that the check ends with the refusal, that no violation of an assertion is reported
     * or recorded, and that the completed executions are among the three of {@link
     * #refusalIsNotReportedAsAViolation}, each at most once.
     *
     * @param name the row's name, also the name of the symbolic integer
     * @param program the program, applied to the name of the symbolic integer
     */
    private static void assertRefusedWithoutViolation(
            String name, BiFunction<SymbolicNamesUnderTrustProgram, String, Execution> program)
            throws Exception {
        Checked checked = check(name, program);
        List<String> unexpected = new ArrayList<>(outcomes(checked.executions()));
        unexpected.remove("before=false read=-1 after=false");
        unexpected.remove("before=true read=0 after=true");
        unexpected.remove("before=true read=1 after=true");
        boolean violation = mentions(checked.error(), "Assertion error");
        for (Throwable e = checked.error(); e != null; e = e.getCause()) {
            violation |= e instanceof AssertionError;
        }
        boolean violationReported = violation;
        assertAll(
                () ->
                        assertTrue(
                                mentions(checked.error(), REFUSAL),
                                "the check must end with the refusal, but its error is "
                                        + checked.error()),
                () ->
                        assertFalse(
                                violationReported,
                                "a violation of the assertion is reported: " + checked.error()),
                () ->
                        assertFalse(
                                Files.exists(checked.reports().resolve("replay_trace.json")),
                                "a violating trace is recorded"),
                () -> assertEquals(List.of(), unexpected, "unexpected or repeated outcomes"));
    }

    /**
     * The same threads, all constructed by main, so T is task 3 in every execution and the program
     * is not refused. The four executions of the class comment, each exactly once.
     */
    @Test
    public void evaluatorWithFixedId() throws Exception {
        assertFourExecutions("fixed", 3, SymbolicNamesUnderTrustProgram::idOfTheEvaluatorIsFixed);
    }

    /**
     * A thread keeps its task id, but it is the second thread that main starts in some executions
     * and the third in others. Main reads {@code x}, which W writes: two sources, 0 and 1. A
     * evaluates {@code u != 42} twice: two results, the second evaluation repeating the first. This
     * gives the four outcomes of the class comment, each in one execution. The value read decides
     * the order of the starts, so it adds no execution. No id changes, so the program is not
     * refused.
     */
    @Test
    public void otherOrderOfStartsIsNotRefused() throws Exception {
        assertFourExecutions("starts", 2, SymbolicNamesUnderTrustProgram::orderOfStartsDiffers);
    }

    /**
     * As {@link #otherOrderOfStartsIsNotRefused}, with the same four executions, but W writes after
     * A has evaluated. In the first execution main reads 0 and A gets true; the other result of A
     * is still to be explored when the write of W changes the source of the read. The executions in
     * which main reads 1, and starts B first, are therefore explored before trust comes back to a
     * graph in which main reads 0 and starts A first. That graph is replayed with the ids it was
     * made with, whatever the executions in between did, so the program is not refused.
     */
    @Test
    public void returnToAnEarlierOrderOfStartsIsNotRefused() throws Exception {
        assertFourExecutions(
                "returned",
                2,
                SymbolicNamesUnderTrustProgram::orderOfStartsDiffersAndWriteIsLate);
    }

    /**
     * Requires that the check completes with the four executions of the class comment, each exactly
     * once, and that the symbolic integer has the same solver variable in all of them.
     *
     * @param name the row's name, also the name of the symbolic integer
     * @param task the task that creates the symbolic integer
     * @param program the program, applied to the name of the symbolic integer
     */
    private static void assertFourExecutions(
            String name,
            int task,
            BiFunction<SymbolicNamesUnderTrustProgram, String, Execution> program)
            throws Exception {
        Checked checked = check(name, program);
        if (checked.error() != null) {
            throw new AssertionError("the check did not complete", checked.error());
        }
        List<Execution> runs = checked.executions();
        Set<String> variables = new TreeSet<>();
        for (Execution e : runs) {
            variables.add(e == null ? "none: the thread did not end" : e.variable());
        }
        JmcModelCheckerReport report = checked.report();
        assertAll(
                () ->
                        assertEquals(
                                List.of(),
                                contradictory(runs),
                                "executions in which the two evaluations differ"),
                () -> assertEquals(EXPECTED, outcomes(runs), "outcomes, one per execution"),
                () -> assertEquals(EXPECTED.size(), report.getTotalIterations(), "executions"),
                () -> assertEquals(0, report.getBlockedIterations(), "blocked executions"),
                () ->
                        assertEquals(
                                Set.of("SymbolicInteger@" + name + "_" + task),
                                variables,
                                "names of the variable"));
    }
}
