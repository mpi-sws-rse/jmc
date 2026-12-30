package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The strategies jmt on an object that is not created again in every run and that a run
 * changes: the next run would start from a state that no execution of the program has, so the
 * check is rejected by name.
 */
@JmcIgnoreInstrumentation
public class JmtObjectOfAnEarlierRunTest {

    private static Set<Integer> found(
            String strategy, ToIntFunction<JmtObjectOfAnEarlierRunProgram> program)
            throws Exception {
        Set<Integer> values = new TreeSet<>();
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(100)
                        .strategyType(strategy)
                        .reportPath("build/test-results/jmt-object-of-an-earlier-run")
                        .build();
        new JmcModelChecker(config)
                .check(
                        new JmcFunctionalTestTarget(
                                "earlier-run",
                                () -> {
                                    int value =
                                            program.applyAsInt(
                                                    new JmtObjectOfAnEarlierRunProgram());
                                    synchronized (values) {
                                        values.add(value);
                                    }
                                }));
        return values;
    }

    private static void rejected(
            String strategy,
            ToIntFunction<JmtObjectOfAnEarlierRunProgram> program,
            String field,
            String object) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> found(strategy, program), strategy);
        String message = String.valueOf(e.getMessage());
        assertTrue(
                message.contains("cannot tell the initial value of the field")
                        && message.contains(field)
                        && message.contains("is not created again in every execution")
                        && message.contains("The object is " + object),
                strategy + ": " + message);
    }

    /**
     * An enum with a field that can change is refused for every strategy at its first access,
     * and the check ends after its first run: that refusal is the one that answers.
     */
    @Test
    public void aCounterInAnEnumConstantIsRejected() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    found(
                                            strategy,
                                            JmtObjectOfAnEarlierRunProgram
                                                    ::countInAnEnumConstant),
                            strategy);
            String message = String.valueOf(e.getMessage());
            assertTrue(
                    message.contains("$Counter has the field hits that can change")
                            && message.contains("is not created again in every execution"),
                    strategy + ": " + message);
        }
    }

    @Test
    public void aCounterInAnArrayFromOutsideIsRejected() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            int[] cell = new int[1];
            rejected(
                    strategy,
                    p -> p.countInAnArrayFromOutside(cell),
                    "array element 0",
                    "reached from outside the execution.");
        }
    }

    /**
     * A failure of the program that the first run shows for certain is reported, and not the
     * refusal of the second run, which finds the array changed: the first run started from
     * the initial memory.
     */
    @Test
    public void aCertainFailureOfTheFirstRunIsReportedAndNotTheRefusal() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            int[] cell = new int[1];
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> found(strategy, p -> p.countAndFail(cell)),
                            strategy);
            String message = String.valueOf(e.getMessage());
            assertTrue(
                    message.contains("counted and failed")
                            && !message.contains("cannot tell the initial value"),
                    strategy + ": " + message);
        }
    }

    /**
     * As above, for a program with two executions without a data race: if the strategy goes
     * on after the failure of the first run, the second run finds the array changed, and
     * the failure of the first is still what is reported.
     */
    @Test
    public void aCertainFailureIsReportedAlsoIfALaterRunFindsTheArrayChanged() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            int[] cell = new int[1];
            java.util.concurrent.atomic.AtomicInteger runs =
                    new java.util.concurrent.atomic.AtomicInteger();
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    found(
                                            strategy,
                                            p -> {
                                                runs.incrementAndGet();
                                                return p.countAndFailInTwoOrders(cell);
                                            }),
                            strategy);
            String message = String.valueOf(e.getMessage());
            assertTrue(runs.get() >= 2, strategy + ": runs " + runs.get());
            assertTrue(
                    message.contains("counted and failed in two orders")
                            && !message.contains("cannot tell the initial value"),
                    strategy + ": " + message);
        }
    }

    /**
     * An object from outside that no run writes holds its initial value in every run. Not
     * for jmt-well-behaved, which has one run for this program.
     */
    @Test
    public void anArrayFromOutsideThatIsOnlyReadIsAccepted() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            int[] cell = {7};
            assertEquals(Set.of(7), found(strategy, p -> p.readAnArrayFromOutside(cell)));
        }
    }

    /**
     * An object that every run creates is not one of an earlier run, and the check ends without
     * an error. The values are compared only where every run is an execution: a run in which
     * the strategy tries a value for a read, and which it drops, is seen here too.
     */
    @Test
    public void anArrayOfTheRunIsAccepted() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            assertTrue(
                    found(strategy, JmtObjectOfAnEarlierRunProgram::countInAnArrayOfTheRun)
                            .contains(0),
                    strategy);
        }
        assertEquals(
                Set.of(0),
                found("jmt-well-behaved", JmtObjectOfAnEarlierRunProgram::countInAnArrayOfTheRun));
    }

    /**
     * The program has one execution without an unjustified read, so the check has one run and
     * no later run that would find the changed object.
     */
    @Test
    public void oneRunIsNotRejected() throws Exception {
        int[] cell = new int[1];
        assertEquals(Set.of(0), found("jmt-well-behaved", p -> p.countOnce(cell)));
    }

    /** The first access of the later run is a write: rejected as well. */
    @Test
    public void aBoxFromOutsideThatEveryRunAssignsIsRejected() {
        JmtObjectOfAnEarlierRunProgram.Box box = new JmtObjectOfAnEarlierRunProgram.Box();
        rejected(
                "jmt",
                p -> p.assignABoxFromOutside(box),
                "$Box.n:",
                "reached from outside the execution.");
    }

    /**
     * The write is one of a thread, to a volatile field; the later run reads another field.
     * Not under jmt-well-behaved, which has one run of this program.
     */
    @Test
    public void aBoxFromOutsideThatAThreadWritesIsRejected() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            JmtObjectOfAnEarlierRunProgram.Box box = new JmtObjectOfAnEarlierRunProgram.Box();
            rejected(
                    strategy,
                    p -> p.aThreadWritesABoxFromOutside(box),
                    "$Box.n:",
                    "reached from outside the execution.");
        }
    }

    /**
     * The only write is one that the stopped main thread makes on its way out, after the end
     * of the run. It reaches memory, so the next run is rejected and does not fail the
     * assertion of the program, which fails in no execution.
     */
    @Test
    public void aWriteAfterTheEndOfARunIsKnownToTheNextRun() {
        int[] cell = new int[1];
        rejected(
                "jmt-blocked",
                p -> {
                    p.writeInFinally(cell);
                    return 0;
                },
                "array element 0",
                "reached from outside the execution.");
    }

    /**
     * An atomic integer that an earlier check has created is changed in this check only by an
     * update, which stores without a write event. The next run finds the changed value and is
     * rejected.
     */
    @Test
    public void anAtomicThatARunOnlyUpdatesIsRejected() throws Exception {
        found("jmt", JmtObjectOfAnEarlierRunProgram::createAnAtomic);
        rejected(
                "jmt",
                JmtObjectOfAnEarlierRunProgram::updateTheKeptAtomic,
                "JmcAtomicInteger.value",
                "reached from outside the execution.");
    }

    /**
     * The only change of the atomic integer is an update that a stopped thread other than main
     * makes on its way out, after the end of the run. The thread waits for ever, so every run
     * ends blocked: this test and the next one are for the variant that accepts such runs only.
     */
    @Test
    public void anUpdateOfAThreadAfterTheEndOfARunIsKnownToTheNextRun() throws Exception {
        found("jmt", JmtObjectOfAnEarlierRunProgram::createAnAtomic);
        rejected(
                "jmt-blocked",
                p -> {
                    p.aThreadUpdatesInFinally(true);
                    return 0;
                },
                "JmcAtomicInteger.value",
                "reached from outside the execution.");
    }

    /**
     * The same with a compare-and-set that fails, so that the atomic integer keeps its value.
     * The strategy is told of the update and not of its result, and rejects the next run all
     * the same. This is a chosen over-approximation and not the meaning of the update: it can
     * reject a run that has changed nothing, and never accepts one that has.
     */
    @Test
    public void anUpdateAfterTheEndThatDoesNotStoreIsTakenForAWrite() throws Exception {
        found("jmt", JmtObjectOfAnEarlierRunProgram::createAnAtomic);
        rejected(
                "jmt-blocked",
                p -> {
                    p.aThreadUpdatesInFinally(false);
                    return 0;
                },
                "JmcAtomicInteger.value",
                "reached from outside the execution.");
    }
}
