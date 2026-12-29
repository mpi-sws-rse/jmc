package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Trust runs an execution again to reach a point where it can go on differently. If the program
 * does not repeat the execution, the check has to end with a message, not with wrong numbers or by
 * hanging.
 *
 * <p>The tests of initialisers come last: every execution of a later check in the same JVM runs those
 * initialisers again, and the other programs are to be checked without these steps.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class RepeatedExecutionTest {

    private final List<Integer> ends = new ArrayList<>();

    private JmcModelCheckerReport check(String what, SchedulingPolicy policy) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(100)
                                .seed(1L)
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "repeated", () -> RepeatedExecutionProgram.run(what, ends::add)));
    }

    /** The two orders of the lock. */
    @Order(1)
    @ParameterizedTest
    @CsvSource({
        "nothing, FIFO", "nothing, LIFO", "nothing, RANDOM",
        "pool, FIFO", "pool, LIFO", "pool, RANDOM",
        "no such element, FIFO", "no such element, LIFO", "no such element, RANDOM",
        "notification, FIFO", "notification, LIFO", "notification, RANDOM",
        "early wait for a pool, FIFO", "early wait for a pool, LIFO", "early wait for a pool, RANDOM"
    })
    public void repeats(String what, SchedulingPolicy policy) throws Exception {
        JmcModelCheckerReport report = check(what, policy);
        assertEquals(List.of(2, 2), ends);
        assertEquals(2, report.getTotalIterations());
        assertEquals(0, report.getBlockedIterations());
    }

    private void isNotRepeated(String what, SchedulingPolicy policy, String... parts) {
        ends(what, policy, "This is no result about the program: it did not repeat", parts);
    }

    private void ends(String what, SchedulingPolicy policy, String start, String... parts) {
        String message =
                assertThrows(JmcCheckerException.class, () -> check(what, policy)).getMessage();
        assertTrue(message.startsWith(start), message);
        for (String part : parts) {
            assertTrue(message.contains(part), message);
        }
        assertEquals(List.of(2), ends, "the first execution is complete, the second one is not");
    }

    /** Whether every execution initialises a class at its first use, not at the start. */
    private static boolean initialisesAtFirstUse() {
        return "on".equals(System.getProperty("jmc.managedStatics"));
    }

    /**
     * The first execution initialises the class where main uses it, after the lock. Later ones do it
     * at their start, unless every execution does it at the first use.
     */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void initialiserAtAnotherMoment(SchedulingPolicy policy) throws Exception {
        if (initialisesAtFirstUse()) {
            repeats("initialiser " + policy, policy);
            return;
        }
        isNotRepeated(
                "initialiser " + policy,
                policy,
                "before: write of org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock.token by task 1",
                "now: write of the static field ",
                ".number by task 1");
    }

    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void initialiserAndPool(SchedulingPolicy policy) throws Exception {
        if (initialisesAtFirstUse()) {
            repeats("pool, initialiser " + policy, policy);
            return;
        }
        isNotRepeated("pool, initialiser " + policy, policy, "now: write of the static field ");
    }

    /**
     * Correct programs that trust cannot run again: it takes a step for which it records no
     * operation, or none for one that it records.
     */
    @Order(2)
    @ParameterizedTest
    @CsvSource({
        "access through null, two operations of task 1, FIFO",
        "access through null, two operations of task 1, LIFO",
        "access through null, two operations of task 1, RANDOM"
    })
    public void stepsAndOperationsDoNotMatch(String what, String why, SchedulingPolicy policy) {
        ends(what, policy, "not supported: " + why);
    }

    /** Trust gives no random number: the first execution ends the check already. */
    @Order(2)
    @ParameterizedTest
    @CsvSource({
        "random number, FIFO",
        "random number, LIFO",
        "random number, RANDOM",
        "random number before a join, FIFO",
        "random number before a join, LIFO",
        "random number before a join, RANDOM",
        "random number of a halted thread, FIFO",
        "random number of a halted thread, LIFO",
        "random number of a halted thread, RANDOM"
    })
    public void randomNumber(String what, SchedulingPolicy policy) {
        String message =
                assertThrows(JmcCheckerException.class, () -> check(what, policy)).getMessage();
        assertTrue(
                message.contains("REACTIVE_EVENT_RANDOM_VALUE is not supported by the strategy"),
                message);
        // A halted thread can ask before main ends or after it.
        assertTrue(ends.size() <= (what.contains("halted") ? 1 : 0), "complete executions: " + ends);
    }

    /** The same program as in {@link #randomNumber}, without the number. */
    @Order(2)
    @ParameterizedTest
    @CsvSource({"halted thread, FIFO", "halted thread, LIFO", "halted thread, RANDOM"})
    public void haltedThread(String what, SchedulingPolicy policy) throws Exception {
        JmcModelCheckerReport report = check(what, policy);
        assertEquals(List.of(2, 2), ends);
        assertEquals(2, report.getTotalIterations());
        assertEquals(2, report.getBlockedIterations());
    }

    /** The same field of the same class, but of the other object. */
    @Order(3)
    @ParameterizedTest
    @ValueSource(strings = {"other object", "other object, wrapped"})
    public void otherObject(String what) {
        isNotRepeated(
                what, SchedulingPolicy.FIFO, "Cell.value by task 1; now: the same on another object");
    }

    /** An element of an array: the other index, or the same index of another array. */
    @Order(3)
    @ParameterizedTest
    @CsvSource({"other element, write of element", "other array, the same on another object"})
    public void otherElement(String what, String now) {
        isNotRepeated(
                what, SchedulingPolicy.FIFO, "before: write of element ", " of an array of int by task 1; now: " + now);
    }

    /** The first execution writes where the next one goes on to the join. */
    @Order(4)
    @Test
    public void joinInPlaceOfAWrite() {
        RepeatedExecutionProgram.WrittenOnce.done = false;
        isNotRepeated(
                "write only once",
                SchedulingPolicy.FIFO,
                "before: write of ",
                "Cell.value by task 1; now: request of a join by task 1");
    }

    /** The execution that is run again takes a step without an operation where the first one writes or joins. */
    @Order(4)
    @ParameterizedTest
    @ValueSource(strings = {"write", "join"})
    public void stepWithoutAnOperation(String first) {
        RepeatedExecutionProgram.Assumptions.count = 0;
        ends(
                first + ", then step without an operation",
                SchedulingPolicy.FIFO,
                "not supported: task 1 took a step for which trust records no operation, in an execution"
                        + " that is run again");
    }

    /**
     * The condition of an assumption is not the same when the execution is run again. A thread whose
     * assumption is false ends there.
     */
    @Order(4)
    @ParameterizedTest
    @CsvSource({"false, true", "true, false"})
    public void otherResultOfAnAssumption(String before, String now) {
        RepeatedExecutionProgram.Assumptions.count = 0;
        String message =
                assertThrows(
                                JmcCheckerException.class,
                                () ->
                                        check(
                                                "assumption " + before + ", then " + now,
                                                SchedulingPolicy.FIFO))
                        .getMessage();
        assertTrue(message.startsWith("This is no result about the program"), message);
        assertTrue(
                message.contains(
                        "before: "
                                + before
                                + " assumption by task 2; now: "
                                + now
                                + " assumption by task 2"),
                message);
    }

    /** A task that has failed before the difference is what the check reports. */
    @Order(5)
    @Test
    public void afterAFailure() {
        RepeatedExecutionProgram.WrittenOnce.done = false;
        String message =
                assertThrows(
                                JmcCheckerException.class,
                                () -> check("failure, then other object", SchedulingPolicy.FIFO))
                        .getMessage();
        assertTrue(message.contains("of the thread"), message);
        assertEquals(List.of(2), ends);
    }

    /** An estimator runs executions again as well. */
    @Order(6)
    @ParameterizedTest
    @ValueSource(strings = {"trust-estimation", "wg-trust-estimation", "testor"})
    public void underAnEstimator(String estimator) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(estimator)
                                .numIterations(100)
                                .seed(1L)
                                .build());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "repeated",
                        () -> RepeatedExecutionProgram.run("other object", ends::add));
        String message =
                assertThrows(JmcCheckerException.class, () -> checker.check(target)).getMessage();
        assertTrue(message.contains("the same on another object"), message);
    }
}
