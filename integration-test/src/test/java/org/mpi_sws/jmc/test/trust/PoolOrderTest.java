package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Tasks that wait for a worker of their pool, under trust. A pool with one worker runs its tasks one
 * after the other in the order of their submission; the expected executions are derived by hand from
 * that. With two or more workers a task that has to wait is not supported.
 */
@JmcIgnoreInstrumentation
public class PoolOrderTest {

    /** A program of {@link PoolOrderProgram}. */
    private interface Program {
        String run(PoolOrderProgram programs) throws Exception;
    }

    /** Trust without a bound on the events, which a refusal does not need. */
    private static JmcCheckerConfiguration config(
            TrustStrategy.SchedulingPolicy policy, String reportPath, boolean debug)
            throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .schedulingPolicy(policy)
                .seed(1L)
                .numIterations(1000)
                .maxEvents(0L)
                .reportPath(reportPath)
                .debug(debug)
                .build();
    }

    /** Explores the program and returns what each completed execution returned, sorted. */
    private static List<String> explore(
            String name, TrustStrategy.SchedulingPolicy policy, Program program) throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        JmcModelCheckerReport report = run(name, policy, seen, program);
        List<String> sorted = new ArrayList<>(seen);
        Collections.sort(sorted);
        assertEquals(sorted.size(), report.getTotalIterations(), "completed executions");
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
        return sorted;
    }

    /** Explores the program and adds what each completed execution returned to {@code seen}. */
    private static JmcModelCheckerReport run(
            String name, TrustStrategy.SchedulingPolicy policy, List<String> seen, Program program)
            throws Exception {
        JmcCheckerConfiguration config =
                config(policy, Files.createTempDirectory("jmc-pool-order").toString(), false);
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        name,
                        () -> {
                            try {
                                seen.add(program.run(new PoolOrderProgram()));
                            } catch (RuntimeException e) {
                                throw e;
                            } catch (Exception e) {
                                throw new AssertionError(e);
                            }
                        });
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60),
                () -> {
                    return new JmcModelChecker(config).check(target);
                });
    }

    /** Explores the program under every policy and compares the executions with the expected ones. */
    private static void check(String name, Program program, String... expected) throws Exception {
        for (TrustStrategy.SchedulingPolicy policy : TrustStrategy.SchedulingPolicy.values()) {
            assertEquals(List.of(expected), explore(name, policy, program), name + " " + policy);
        }
    }

    /** The reader is the second task: it runs after the writer. One execution. */
    @Test
    public void writeThenRead() throws Exception {
        check("writeThenRead", PoolOrderProgram::writeThenRead, "1");
    }

    /** The write is before, between or after the two reads, which have one order. */
    @Test
    public void writeOfTheSubmitter() throws Exception {
        check(
                "writeOfTheSubmitter",
                PoolOrderProgram::writeOfTheSubmitter,
                "0,0",
                "0,1",
                "1,1");
    }

    /** Either thread can submit first, and the tasks run in that order. */
    @Test
    public void twoSubmitters() throws Exception {
        check("twoSubmitters", PoolOrderProgram::twoSubmitters, "0", "1");
    }

    /**
     * FIFO runs main first, so that the third task has to wait: the check ends with an error that
     * says so. It does not report a complete exploration.
     */
    @Test
    public void threeOnTwoWorkers() {
        String message = checkRefused("threeOnTwoWorkers", PoolOrderProgram::threeOnTwoWorkers);
        assertFalse(message.contains("has also thrown"), message);
    }

    /** As {@link #threeOnTwoWorkers}: what ends the execution is not named as an error of the program. */
    @Test
    public void threeOnTwoWorkersWrapped() {
        String message =
                checkRefused(
                        "threeOnTwoWorkersWrapped",
                        programs -> {
                            try {
                                return programs.threeOnTwoWorkers();
                            } catch (Throwable e) {
                                throw new RuntimeException(new InvocationTargetException(e));
                            }
                        });
        assertFalse(message.contains("has also thrown"), message);
    }

    /** As {@link #threeOnTwoWorkers}, submitted by a thread that main waits for. */
    @Test
    public void threeOnTwoWorkersOfAThread() {
        checkRefused("threeOnTwoWorkersOfAThread", PoolOrderProgram::threeOnTwoWorkersOfAThread);
    }

    /** The delays of a scheduled pool may order its tasks otherwise than their submission. */
    @Test
    public void twoOnOneScheduledWorker() {
        checkRefused("twoOnOneScheduledWorker", PoolOrderProgram::twoOnOneScheduledWorker);
    }

    /** An error thrown while the refused execution unwinds is named with the refusal. */
    @Test
    public void refusedAndThrows() {
        String message = checkRefused("refusedAndThrows", PoolOrderProgram::refusedAndThrows);
        assertTrue(message.contains("thrown while unwinding"), message);
    }

    /** As {@link #refusedAndThrows}; the refusal stays the result if the text of the error fails. */
    @Test
    public void refusedAndThrowsField() {
        String message =
                checkRefused("refusedAndThrowsField", PoolOrderProgram::refusedAndThrowsField);
        assertTrue(message.contains("ErrorWithField"), message);
    }

    /** As {@link #refusedAndThrows}, with the wrappers that a call by reflection adds. */
    @Test
    public void refusedAndThrowsWrapped() {
        String message =
                checkRefused(
                        "refusedAndThrowsWrapped",
                        programs -> {
                            try {
                                return programs.refusedAndThrows();
                            } catch (AssertionError e) {
                                throw new RuntimeException(new InvocationTargetException(e));
                            }
                        });
        assertTrue(message.contains("thrown while unwinding"), message);
        assertFalse(message.contains("InvocationTargetException"), message);
    }

    /** The worker goes on after the task that fails, and the check fails with its error. */
    @Test
    public void executeAndFail() {
        for (TrustStrategy.SchedulingPolicy policy : TrustStrategy.SchedulingPolicy.values()) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    run(
                                            "executeAndFail",
                                            policy,
                                            new ArrayList<>(),
                                            PoolOrderProgram::executeAndFail));
            assertTrue(e.toString().contains("in the task"), policy + ": " + e);
        }
    }

    /** As {@link #refusedAndThrows}; the text of the error is never asked for. */
    @Test
    public void refusedAndThrowsEndless() {
        String message =
                checkRefused("refusedAndThrowsEndless", PoolOrderProgram::refusedAndThrowsEndless);
        assertTrue(message.contains("EndlessError"), message);
    }

    /** As {@link #refusedAndThrowsEndless}, for the cause of the error. */
    @Test
    public void refusedAndThrowsEndlessCause() {
        checkRefused(
                "refusedAndThrowsEndlessCause", PoolOrderProgram::refusedAndThrowsEndlessCause);
    }

    /** The worker of a halted task runs the task that asks; the check still ends as incomplete. */
    @Test
    public void asksAfterAHaltedTask() {
        checkRefused("asksAfterAHaltedTask", PoolOrderProgram::asksAfterAHaltedTask);
    }

    /**
     * What a stopped execution asks for after a deadlock does not end the check: the executions
     * without a deadlock are explored, one for each order of the tasks.
     */
    @Test
    public void deadlockThenAsks() throws Exception {
        for (boolean tasksAsk : new boolean[] {false, true}) {
            for (TrustStrategy.SchedulingPolicy policy : TrustStrategy.SchedulingPolicy.values()) {
                List<String> seen = Collections.synchronizedList(new ArrayList<>());
                JmcModelCheckerReport report =
                        run("deadlockThenAsks", policy, seen, p -> p.deadlockThenAsks(tasksAsk, false));
                Collections.sort(seen);
                String name = "tasksAsk " + tasksAsk + " " + policy;
                assertEquals(List.of("1", "2"), seen, name);
                assertEquals(1, report.getBlockedIterations(), name);
            }
        }
    }

    /** In Java the time limit would end the wait: that is what is reported, not the question after it. */
    @Test
    public void deadlockInTermination() {
        assertEquals(
                "not supported: awaitTermination of a thread pool in a deadlock, under trust",
                checkRefused("deadlockInTermination", PoolOrderProgram::deadlockInTermination));
    }

    /** As {@link #deadlockThenAsks}: the failure of another execution is found under every policy. */
    @Test
    public void deadlockThenAsksAndFails() {
        for (TrustStrategy.SchedulingPolicy policy : TrustStrategy.SchedulingPolicy.values()) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    run(
                                            "deadlockThenAsksAndFails",
                                            policy,
                                            new ArrayList<>(),
                                            p -> p.deadlockThenAsks(false, true)));
            assertTrue(e.toString().contains("wrote last"), policy + ": " + e);
        }
    }

    private static String checkRefused(String name, Program program) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> explore(name, TrustStrategy.SchedulingPolicy.FIFO, program));
        assertTrue(String.valueOf(e.getMessage()).contains("not supported"), e.getMessage());
        return e.getMessage();
    }

    /** The first task ends by an exception; the second one still runs after it. */
    @Test
    public void afterATaskThatFails() throws Exception {
        check("afterATaskThatFails", PoolOrderProgram::afterATaskThatFails, "1");
    }

    /** Of the two tasks that wait, none, the last or both are removed before they begin. */
    @Test
    public void removedTasks() throws Exception {
        check("removedTasks", PoolOrderProgram::removedTasks, "0,3", "1,1", "2,0");
    }

    /** The submission is before or after the shutdown. */
    @Test
    public void shutdownAndSubmission() throws Exception {
        check("oneWorker", PoolOrderProgram::shutdownOfOneWorker, "ran 1", "rejected");
        check("twoWorkers", PoolOrderProgram::shutdownOfTwoWorkers, "ran 1", "rejected");
        check("scheduled", PoolOrderProgram::shutdownOfAScheduledPool, "ran 1", "rejected");
        check("now", PoolOrderProgram::shutdownNowOfOneWorker, "ran 1", "rejected");
    }

    /** The submission is rejected as in Java; that no worker is free does not matter. */
    @Test
    public void submissionAfterShutdown() throws Exception {
        check("submissionAfterShutdown", PoolOrderProgram::submissionAfterShutdown, "rejected");
    }

    /** The answer depends on an order that trust does not see. */
    @Test
    public void asksForTheEnd() {
        checkRefused("asksForTheEnd", PoolOrderProgram::asksForTheEnd);
    }

    /** Only the thread that has waited for the end itself may ask for it. */
    @Test
    public void anotherThreadWaited() {
        checkRefused("anotherThreadWaited", PoolOrderProgram::anotherThreadWaited);
    }

    /** As {@link #anotherThreadWaited}, for a scheduled pool. */
    @Test
    public void anotherThreadWaitedScheduled() {
        checkRefused(
                "anotherThreadWaitedScheduled", PoolOrderProgram::anotherThreadWaitedScheduled);
    }

    /** Whether the task has begun depends on an order that trust does not see. */
    @Test
    public void cancels() {
        checkRefused("cancels", PoolOrderProgram::cancels);
    }

    /** The thread that has waited for the task cancels it: too late. One execution. */
    @Test
    public void cancelsAfterItWaited() throws Exception {
        check("cancelsAfterItWaited", PoolOrderProgram::cancelsAfterItWaited, "7,false");
    }

    /** The thread that has waited asks for the end. One execution. */
    @Test
    public void asksAfterItWaited() throws Exception {
        check("asksAfterItWaited", PoolOrderProgram::asksAfterItWaited, "true");
    }

    /** The second shutdown changes nothing: the thread asks before or after the first. */
    @Test
    public void secondShutdown() throws Exception {
        check("secondShutdown", PoolOrderProgram::secondShutdown, "false", "true");
    }

    /** Both submissions run the body of the thread. */
    @Test
    public void sameThreadTwice() throws Exception {
        check("sameThreadTwice", PoolOrderProgram::sameThreadTwice, "2");
    }

    /** The order starts anew in every execution, also if the pool does not. */
    @Test
    public void keptPool() throws Exception {
        for (TrustStrategy.SchedulingPolicy policy : TrustStrategy.SchedulingPolicy.values()) {
            PoolOrderProgram.Kept.clear();
            assertEquals(
                    List.of("0,0", "0,1", "1,1"),
                    explore("keptPool", policy, PoolOrderProgram::keptPool),
                    "keptPool " + policy);
        }
    }

    /** A task submits another one to its own pool and does not wait for it. One execution. */
    @Test
    public void taskSubmitsToItsPool() throws Exception {
        check("taskSubmitsToItsPool", PoolOrderProgram::taskSubmitsToItsPool, "1");
    }

    /** No task waits for a worker, so the pool is supported. One execution. */
    @Test
    public void thirdTaskFindsAFreeWorker() throws Exception {
        check(
                "thirdTaskFindsAFreeWorker",
                PoolOrderProgram::thirdTaskFindsAFreeWorker,
                "1,2,3");
    }

    /**
     * The submitter reads what the second task writes. Trust explores the write after the read, so it
     * takes the second task out of the execution and adds it again.
     */
    @Test
    public void readOfTheSubmitter() throws Exception {
        check("readOfTheSubmitter", PoolOrderProgram::readOfTheSubmitter, "0", "1");
    }
}
