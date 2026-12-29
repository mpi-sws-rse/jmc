package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * JMC does not model {@code Thread.interrupt()}. A program that interrupts a thread during a check
 * ends the check as not supported, whatever the state of that thread, the form of the call and
 * the strategy, and also if the program catches the exception. So does one that interrupts a group
 * of threads. A method {@code interrupt()} of a class that is no thread is called as usual, and
 * outside a check nothing is refused.
 *
 * <p>A task that the runtime has told to stop is on its way out: its interrupt is neither refused
 * nor made, and the check reports what it would report without it. The next task on the same
 * thread of a pool is not on its way out.
 *
 * <p>If the runtime ends a wait that nobody has notified, the program gets no {@link
 * InterruptedException}: a {@code catch} block that restores the interrupt flag is not entered.
 */
@JmcIgnoreInstrumentation
public class InterruptRefusedTest {

    /** Iterations under random and pct; trust ends by itself. */
    private static final int ITERATIONS = 50;

    /** The largest number of events of an execution in the checks that this bound ends. */
    private static final long MAX_EVENTS = 500;

    /** The time limit of a check. */
    private static final Duration LIMIT = Duration.ofSeconds(60);

    /** Runs a check of the program with the strategy, within {@link #LIMIT}. */
    private static JmcModelCheckerReport check(String strategy, Consumer<InterruptPrograms> body)
            throws Exception {
        return check(configuration(strategy), body);
    }

    /** The configuration of a check with the strategy. */
    private static JmcCheckerConfiguration.Builder configuration(String strategy) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                .numIterations(ITERATIONS)
                .seed(1L)
                .reportPath("build/test-results/jmc-report");
    }

    /** Runs a check of the program with the configuration, within {@link #LIMIT}. */
    private static JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder configuration, Consumer<InterruptPrograms> body)
            throws Exception {
        JmcModelChecker checker = new JmcModelChecker(configuration.build());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "interrupt", () -> body.accept(new InterruptPrograms()));
        return assertTimeoutPreemptively(LIMIT, () -> checker.check(target));
    }

    /** The check fails with the refusal of the interrupt, and nothing else. */
    private static void refused(String strategy, Consumer<InterruptPrograms> body) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, body));
        assertEquals("not supported: java.lang.Thread.interrupt()", thrown.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
    }

    /** The check passes, and under random and pct after all its iterations. */
    private static int passes(String strategy, Consumer<InterruptPrograms> body)
            throws Exception {
        int iterations = check(strategy, body).getTotalIterations();
        if (strategy.equals("trust")) {
            assertTrue(iterations > 0, "no execution");
        } else {
            assertEquals(ITERATIONS, iterations, "iterations");
        }
        return iterations;
    }

    /**
     * Main interrupts the worker if it has seen it run. Under trust one read is enough: trust
     * explores each value that the read can return.
     */
    private static void startedWorker(String strategy) {
        int reads = strategy.equals("trust") ? 1 : 20;
        refused(strategy, p -> p.interruptsStartedWorker(reads));
    }

    /** The interrupt is refused before the overriding method of the thread class is entered. */
    private static void overridingSubclass(String strategy) {
        int[] entered = new int[1];
        refused(strategy, p -> p.interruptsOverridingSubclass(() -> entered[0]++));
        assertEquals(0, entered[0], "calls of the overriding method");
    }

    /** The overriding method is entered, and its call on {@code super} is refused. */
    private static void superInOverridingMethod(String strategy) {
        int[] entered = new int[1];
        refused(
                strategy,
                p ->
                        p.overridingSubclassInterruptedBy(
                                () -> entered[0]++, t -> ((Thread) t).interrupt()));
        assertEquals(1, entered[0], "calls of the overriding method");
    }

    /** Every call reaches the method of the class that is no thread. */
    private static void noThread(String strategy) throws Exception {
        int[] ran = new int[1];
        int iterations = passes(strategy, p -> p.interruptsWhatIsNoThread(() -> ran[0]++));
        assertEquals(iterations, ran[0], "iterations in which all calls were made");
    }

    /** Every call through the interface reaches the method of the class that is no thread. */
    private static void noThreadThroughInterface(String strategy) throws Exception {
        int[] ran = new int[1];
        int iterations =
                passes(
                        strategy,
                        p -> p.interruptsWhatIsNoThreadThroughInterface(() -> ran[0]++));
        assertEquals(iterations, ran[0], "iterations in which all calls were made");
    }

    /**
     * Runs a check that the number of events ends in its first iteration.
     *
     * @param passed how often main goes on after an interrupt of itself
     * @return what the check throws
     */
    private static JmcCheckerException endedByBound(
            String strategy, int passed, BiConsumer<InterruptPrograms, Runnable> body) {
        int[] left = new int[1];
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        configuration(strategy).maxEvents(MAX_EVENTS),
                                        p -> body.accept(p, () -> left[0]++)));
        assertEquals(passed, left[0], "interrupts passed by main");
        return thrown;
    }

    /** The check is reported as incomplete although main interrupts itself on its way out. */
    private static void incomplete(
            String strategy, BiConsumer<InterruptPrograms, Runnable> body) {
        String message = endedByBound(strategy, 1, body).getMessage();
        assertTrue(message.startsWith("The check is incomplete"), message);
    }

    /**
     * The check is reported as incomplete. The bound ends the wait of main, which does not arrive
     * as an {@link InterruptedException}: the {@code catch} block that restores the flag is not
     * entered.
     */
    private static void incompleteInWait(String strategy) {
        String message =
                endedByBound(strategy, 0, InterruptPrograms::mainWaitsAndRestoresTheFlag)
                        .getMessage();
        assertTrue(message.startsWith("The check is incomplete"), message);
    }

    /** The failure of the worker is reported although main interrupts itself on its way out. */
    private static void workerFailureThenBound(String strategy) {
        AssertionError failure = new AssertionError("of the worker");
        JmcCheckerException thrown =
                endedByBound(strategy, 1, (p, left) -> p.workerFailsAndMainLoops(failure, left));
        assertTrue(thrown.getMessage().contains("of the worker"), thrown.getMessage());
        assertSame(failure, thrown.getCause());
    }

    /** The halted worker is not interrupted, and the check passes. */
    private static void haltedWorker(String strategy) throws Exception {
        int[] left = new int[1];
        int[] interrupted = new int[1];
        int iterations =
                passes(
                        strategy,
                        p ->
                                p.haltedWorkerInterruptsItself(
                                        () -> {
                                            left[0]++;
                                            if (Thread.currentThread().isInterrupted()) {
                                                interrupted[0]++;
                                            }
                                        }));
        assertEquals(iterations, left[0], "iterations in which the worker went on");
        assertEquals(0, interrupted[0], "iterations in which the worker was interrupted");
    }

    /**
     * The check fails with the refusal of the interrupt of a group of threads. The check runs in a
     * group of its own, so that an interrupt of the group reaches no thread of the test framework.
     */
    private static void refusedForGroup(String strategy, Consumer<InterruptPrograms> body)
            throws Exception {
        Throwable[] ended = new Throwable[1];
        Thread runner =
                new Thread(
                        new ThreadGroup("check"),
                        () -> {
                            try {
                                check(strategy, body);
                            } catch (Throwable e) {
                                ended[0] = e;
                            }
                        });
        runner.setDaemon(true);
        runner.start();
        runner.join(LIMIT.toMillis() + 30_000L);
        assertFalse(runner.isAlive(), "the check still runs");
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> {
                            if (ended[0] != null) {
                                throw ended[0];
                            }
                        });
        assertEquals("not supported: java.lang.ThreadGroup.interrupt()", thrown.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
    }

    /**
     * The interrupt of the halted task of a pool is not refused, and that of the next task on the
     * same thread is, in the first iteration.
     */
    private static void nextPoolTask(String strategy, boolean scheduled) {
        int[] left = new int[1];
        int[] second = new int[1];
        refused(
                strategy,
                p ->
                        p.haltedPoolTaskAndAnother(
                                scheduled, () -> left[0]++, () -> second[0]++, true));
        assertEquals(1, left[0], "interrupts passed by the halted task");
        assertEquals(1, second[0], "runs of the second task");
    }

    /** Trust does not explore the orders of the tasks of a scheduled pool, and says so. */
    private static void waitsForAScheduledWorker(boolean interrupts) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "trust",
                                        p ->
                                                p.haltedPoolTaskAndAnother(
                                                        true, () -> {}, () -> {}, interrupts)));
        String start = "The check is incomplete: a task has to wait for a worker of a thread pool";
        assertTrue(thrown.getMessage().startsWith(start), thrown.getMessage());
    }

    /**
     * The interrupt of the halted task of a pool is not refused, the next task runs on the same
     * thread, and the check passes.
     */
    private static void haltedPoolTask(String strategy, boolean scheduled) throws Exception {
        int[] left = new int[1];
        int[] second = new int[1];
        Thread[] first = new Thread[1];
        int[] otherThread = new int[1];
        int iterations =
                passes(
                        strategy,
                        p ->
                                p.haltedPoolTaskAndAnother(
                                        scheduled,
                                        () -> {
                                            left[0]++;
                                            first[0] = Thread.currentThread();
                                        },
                                        () -> {
                                            second[0]++;
                                            if (Thread.currentThread() != first[0]) {
                                                otherThread[0]++;
                                            }
                                        },
                                        false));
        assertEquals(iterations, left[0], "iterations in which the halted task went on");
        assertEquals(iterations, second[0], "iterations in which the second task ran");
        assertEquals(0, otherThread[0], "iterations in which it ran on another thread");
    }

    /** What is read back from the serialized form of the object. */
    private static Object readBack(Object object) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(object);
        }
        try (ObjectInputStream in =
                new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return in.readObject();
        }
    }

    /** Main catches the refusal, once: the check ends with that iteration. */
    private static void caughtByMain(String strategy) {
        int[] caught = new int[1];
        refused(strategy, p -> p.mainCatches(() -> caught[0]++));
        assertEquals(1, caught[0], "refusals caught");
    }

    /** The worker catches the refusal, once: the check ends with that iteration. */
    private static void caughtByWorker(String strategy) {
        int[] caught = new int[1];
        refused(strategy, p -> p.workerCatches(() -> caught[0]++));
        assertEquals(1, caught[0], "refusals caught");
    }

    /** A check that is refused, then one of a program that interrupts nobody. */
    private static void secondCheck(String strategy) throws Exception {
        refused(strategy, InterruptPrograms::interruptsRightAfterStart);
        passes(strategy, InterruptPrograms::interruptsNobody);
    }

    /** Main interrupts a worker that it has seen run; strategy random. */
    @Test
    public void startedWorkerRandom() {
        startedWorker("random");
    }

    /** Main interrupts a worker that it has seen run; strategy pct. */
    @Test
    public void startedWorkerPct() {
        startedWorker("pct");
    }

    /** Main interrupts a worker that it has seen run; strategy trust. */
    @Test
    public void startedWorkerTrust() {
        startedWorker("trust");
    }

    /** Main interrupts the worker right after its start; strategy random. */
    @Test
    public void rightAfterStartRandom() {
        refused("random", InterruptPrograms::interruptsRightAfterStart);
    }

    /** The worker has ended: in Java no effect, and refused all the same; strategy random. */
    @Test
    public void endedWorkerRandom() {
        refused("random", InterruptPrograms::interruptsEndedWorker);
    }

    /** Main interrupts itself; strategy random. */
    @Test
    public void mainItselfRandom() {
        refused("random", InterruptPrograms::mainInterruptsItself);
    }

    /** Main interrupts itself; strategy pct. */
    @Test
    public void mainItselfPct() {
        refused("pct", InterruptPrograms::mainInterruptsItself);
    }

    /** Main interrupts itself; strategy trust. */
    @Test
    public void mainItselfTrust() {
        refused("trust", InterruptPrograms::mainInterruptsItself);
    }

    /** The worker interrupts itself; strategy random. */
    @Test
    public void workerItselfRandom() {
        refused("random", InterruptPrograms::workerInterruptsItself);
    }

    /** The worker interrupts itself; strategy pct. */
    @Test
    public void workerItselfPct() {
        refused("pct", InterruptPrograms::workerInterruptsItself);
    }

    /** The worker interrupts itself; strategy trust. */
    @Test
    public void workerItselfTrust() {
        refused("trust", InterruptPrograms::workerInterruptsItself);
    }

    /** The thread is of a class that inherits the method; strategy random. */
    @Test
    public void subclassRandom() {
        refused("random", InterruptPrograms::interruptsSubclass);
    }

    /** The thread is of a class that inherits the method; strategy pct. */
    @Test
    public void subclassPct() {
        refused("pct", InterruptPrograms::interruptsSubclass);
    }

    /** The thread is of a class that inherits the method; strategy trust. */
    @Test
    public void subclassTrust() {
        refused("trust", InterruptPrograms::interruptsSubclass);
    }

    /** A method of the thread class calls the method on super; strategy random. */
    @Test
    public void throughSuperRandom() {
        refused("random", InterruptPrograms::interruptsThroughSuper);
    }

    /** A method of the thread class calls the method on super; strategy pct. */
    @Test
    public void throughSuperPct() {
        refused("pct", InterruptPrograms::interruptsThroughSuper);
    }

    /** A method of the thread class calls the method on super; strategy trust. */
    @Test
    public void throughSuperTrust() {
        refused("trust", InterruptPrograms::interruptsThroughSuper);
    }

    /** The thread is of a class that overrides the method; strategy random. */
    @Test
    public void overridingSubclassRandom() {
        overridingSubclass("random");
    }

    /** The thread is of a class that overrides the method; strategy pct. */
    @Test
    public void overridingSubclassPct() {
        overridingSubclass("pct");
    }

    /** The thread is of a class that overrides the method; strategy trust. */
    @Test
    public void overridingSubclassTrust() {
        overridingSubclass("trust");
    }

    /** The overriding method calls the one of Thread; strategy random. */
    @Test
    public void superInOverridingMethodRandom() {
        superInOverridingMethod("random");
    }

    /** The overriding method calls the one of Thread; strategy pct. */
    @Test
    public void superInOverridingMethodPct() {
        superInOverridingMethod("pct");
    }

    /** The overriding method calls the one of Thread; strategy trust. */
    @Test
    public void superInOverridingMethodTrust() {
        superInOverridingMethod("trust");
    }

    /** A method reference on the thread is used; strategy random. */
    @Test
    public void referenceOnObjectRandom() {
        refused("random", InterruptPrograms::interruptsByReferenceOnObject);
    }

    /** A method reference on the thread is used; strategy pct. */
    @Test
    public void referenceOnObjectPct() {
        refused("pct", InterruptPrograms::interruptsByReferenceOnObject);
    }

    /** A method reference on the thread is used; strategy trust. */
    @Test
    public void referenceOnObjectTrust() {
        refused("trust", InterruptPrograms::interruptsByReferenceOnObject);
    }

    /** A method reference is used on its argument; strategy random. */
    @Test
    public void referenceOnArgumentRandom() {
        refused("random", InterruptPrograms::interruptsByReferenceOnArgument);
    }

    /** A method reference is used on its argument; strategy pct. */
    @Test
    public void referenceOnArgumentPct() {
        refused("pct", InterruptPrograms::interruptsByReferenceOnArgument);
    }

    /** A method reference is used on its argument; strategy trust. */
    @Test
    public void referenceOnArgumentTrust() {
        refused("trust", InterruptPrograms::interruptsByReferenceOnArgument);
    }

    /** Creating a method reference is not a call; strategy random. */
    @Test
    public void unusedReferencesRandom() throws Exception {
        passes("random", InterruptPrograms::createsReferencesOnly);
    }

    /** Creating a method reference is not a call; strategy pct. */
    @Test
    public void unusedReferencesPct() throws Exception {
        passes("pct", InterruptPrograms::createsReferencesOnly);
    }

    /** Creating a method reference is not a call; strategy trust. */
    @Test
    public void unusedReferencesTrust() throws Exception {
        passes("trust", InterruptPrograms::createsReferencesOnly);
    }

    /** Objects that are no threads; strategy random. */
    @Test
    public void noThreadRandom() throws Exception {
        noThread("random");
    }

    /** Objects that are no threads; strategy pct. */
    @Test
    public void noThreadPct() throws Exception {
        noThread("pct");
    }

    /** Objects that are no threads; strategy trust. */
    @Test
    public void noThreadTrust() throws Exception {
        noThread("trust");
    }

    /** Main catches the refusal and goes on; strategy random. */
    @Test
    public void caughtByMainRandom() {
        caughtByMain("random");
    }

    /** Main catches the refusal and goes on; strategy pct. */
    @Test
    public void caughtByMainPct() {
        caughtByMain("pct");
    }

    /** Main catches the refusal and goes on; strategy trust. */
    @Test
    public void caughtByMainTrust() {
        caughtByMain("trust");
    }

    /** The worker catches the refusal and goes on; strategy random. */
    @Test
    public void caughtByWorkerRandom() {
        caughtByWorker("random");
    }

    /** The worker catches the refusal and goes on; strategy pct. */
    @Test
    public void caughtByWorkerPct() {
        caughtByWorker("pct");
    }

    /** The worker catches the refusal and goes on; strategy trust. */
    @Test
    public void caughtByWorkerTrust() {
        caughtByWorker("trust");
    }

    /** The next check is not affected; strategy random. */
    @Test
    public void secondCheckRandom() throws Exception {
        secondCheck("random");
    }

    /** The next check is not affected; strategy pct. */
    @Test
    public void secondCheckPct() throws Exception {
        secondCheck("pct");
    }

    /** The next check is not affected; strategy trust. */
    @Test
    public void secondCheckTrust() throws Exception {
        secondCheck("trust");
    }

    /** The call is made through an interface; strategy random. */
    @Test
    public void throughInterfaceRandom() {
        refused("random", InterruptPrograms::interruptsThroughInterface);
    }

    /** The call is made through an interface; strategy pct. */
    @Test
    public void throughInterfacePct() {
        refused("pct", InterruptPrograms::interruptsThroughInterface);
    }

    /** The call is made through an interface; strategy trust. */
    @Test
    public void throughInterfaceTrust() {
        refused("trust", InterruptPrograms::interruptsThroughInterface);
    }

    /** A method reference through an interface is used; strategy random. */
    @Test
    public void referenceThroughInterfaceRandom() {
        refused("random", InterruptPrograms::interruptsByReferenceThroughInterface);
    }

    /** A method reference through an interface is used; strategy pct. */
    @Test
    public void referenceThroughInterfacePct() {
        refused("pct", InterruptPrograms::interruptsByReferenceThroughInterface);
    }

    /** A method reference through an interface is used; strategy trust. */
    @Test
    public void referenceThroughInterfaceTrust() {
        refused("trust", InterruptPrograms::interruptsByReferenceThroughInterface);
    }

    /** An object that is no thread, through an interface; strategy random. */
    @Test
    public void noThreadThroughInterfaceRandom() throws Exception {
        noThreadThroughInterface("random");
    }

    /** An object that is no thread, through an interface; strategy pct. */
    @Test
    public void noThreadThroughInterfacePct() throws Exception {
        noThreadThroughInterface("pct");
    }

    /** An object that is no thread, through an interface; strategy trust. */
    @Test
    public void noThreadThroughInterfaceTrust() throws Exception {
        noThreadThroughInterface("trust");
    }

    /** The bound ends main in a loop; strategy random. */
    @Test
    public void boundInLoopRandom() {
        incomplete("random", InterruptPrograms::mainLoopsAndInterruptsItselfAtTheEnd);
    }

    /** The bound ends main in a loop; strategy pct. */
    @Test
    public void boundInLoopPct() {
        incomplete("pct", InterruptPrograms::mainLoopsAndInterruptsItselfAtTheEnd);
    }

    /** The bound ends main in a loop; strategy trust. */
    @Test
    public void boundInLoopTrust() {
        incomplete("trust", InterruptPrograms::mainLoopsAndInterruptsItselfAtTheEnd);
    }

    // The next program has no row for trust, which ends the execution where main waits.

    /** The bound ends main in a wait, without an InterruptedException; strategy random. */
    @Test
    public void boundInWaitRandom() {
        incompleteInWait("random");
    }

    /** The bound ends main in a wait, without an InterruptedException; strategy pct. */
    @Test
    public void boundInWaitPct() {
        incompleteInWait("pct");
    }

    /** An assumption halts the worker; strategy random. */
    @Test
    public void haltedWorkerRandom() throws Exception {
        haltedWorker("random");
    }

    /** An assumption halts the worker; strategy pct. */
    @Test
    public void haltedWorkerPct() throws Exception {
        haltedWorker("pct");
    }

    /** An assumption halts the worker; strategy trust. */
    @Test
    public void haltedWorkerTrust() throws Exception {
        haltedWorker("trust");
    }

    /**
     * A thread has failed and kept its lock, and no task can run: trust stops all tasks. The
     * worker, which waits for the lock, interrupts itself while it is stopped. The interrupt is
     * neither refused nor made, and the check reports the failure of the first thread.
     */
    @Test
    public void stoppedWithAllTasksTrust() {
        AssertionError failure = new AssertionError("of the first thread");
        int[] left = new int[1];
        int[] interrupted = new int[1];
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "trust",
                                        p ->
                                                p.workerWaitsForLockOfFailedThread(
                                                        failure,
                                                        () -> {
                                                            left[0]++;
                                                            if (Thread.currentThread()
                                                                    .isInterrupted()) {
                                                                interrupted[0]++;
                                                            }
                                                        })));
        assertTrue(thrown.getMessage().contains("of the first thread"), thrown.getMessage());
        assertSame(failure, thrown.getCause());
        assertEquals(1, left[0], "interrupts passed by the worker");
        assertEquals(0, interrupted[0], "stopped workers that were interrupted");
    }

    /** A worker fails, then the bound ends main; strategy random. */
    @Test
    public void workerFailureThenBoundRandom() {
        workerFailureThenBound("random");
    }

    /** A worker fails, then the bound ends main; strategy pct. */
    @Test
    public void workerFailureThenBoundPct() {
        workerFailureThenBound("pct");
    }

    /** A worker fails, then the bound ends main; strategy trust. */
    @Test
    public void workerFailureThenBoundTrust() {
        workerFailureThenBound("trust");
    }

    /** Main interrupts its own group of threads; strategy random. */
    @Test
    public void ownGroupRandom() throws Exception {
        refusedForGroup("random", InterruptPrograms::interruptsOwnGroup);
    }

    /** Main interrupts its own group of threads; strategy pct. */
    @Test
    public void ownGroupPct() throws Exception {
        refusedForGroup("pct", InterruptPrograms::interruptsOwnGroup);
    }

    /** Main interrupts its own group of threads; strategy trust. */
    @Test
    public void ownGroupTrust() throws Exception {
        refusedForGroup("trust", InterruptPrograms::interruptsOwnGroup);
    }

    /** Main interrupts the group of the worker; strategy random. */
    @Test
    public void groupOfWorkerRandom() throws Exception {
        refusedForGroup("random", InterruptPrograms::interruptsGroupOfWorker);
    }

    /** Main interrupts the group of the worker; strategy pct. */
    @Test
    public void groupOfWorkerPct() throws Exception {
        refusedForGroup("pct", InterruptPrograms::interruptsGroupOfWorker);
    }

    /** Main interrupts the group of the worker; strategy trust. */
    @Test
    public void groupOfWorkerTrust() throws Exception {
        refusedForGroup("trust", InterruptPrograms::interruptsGroupOfWorker);
    }

    /** A method reference on a group of threads is used; strategy random. */
    @Test
    public void referenceOnGroupRandom() throws Exception {
        refusedForGroup("random", InterruptPrograms::interruptsGroupByReference);
    }

    /** The task after a halted one, in a fixed pool; strategy random. */
    @Test
    public void nextTaskFixedPoolRandom() {
        nextPoolTask("random", false);
    }

    /** The task after a halted one, in a fixed pool; strategy pct. */
    @Test
    public void nextTaskFixedPoolPct() {
        nextPoolTask("pct", false);
    }

    /** The task after a halted one, in a fixed pool; strategy trust. */
    @Test
    public void nextTaskFixedPoolTrust() {
        nextPoolTask("trust", false);
    }

    /** The task after a halted one, in a scheduled pool; strategy random. */
    @Test
    public void nextTaskScheduledPoolRandom() {
        nextPoolTask("random", true);
    }

    /** The task after a halted one, in a scheduled pool; strategy pct. */
    @Test
    public void nextTaskScheduledPoolPct() {
        nextPoolTask("pct", true);
    }

    /** The task after a halted one, in a scheduled pool; trust refuses a task that has to wait. */
    @Test
    public void nextTaskScheduledPoolTrust() {
        waitsForAScheduledWorker(true);
    }

    /** A halted task and another, in a fixed pool; strategy random. */
    @Test
    public void haltedTaskFixedPoolRandom() throws Exception {
        haltedPoolTask("random", false);
    }

    /** A halted task and another, in a fixed pool; strategy pct. */
    @Test
    public void haltedTaskFixedPoolPct() throws Exception {
        haltedPoolTask("pct", false);
    }

    /** A halted task and another, in a fixed pool; strategy trust. */
    @Test
    public void haltedTaskFixedPoolTrust() throws Exception {
        haltedPoolTask("trust", false);
    }

    /** A halted task and another, in a scheduled pool; strategy random. */
    @Test
    public void haltedTaskScheduledPoolRandom() throws Exception {
        haltedPoolTask("random", true);
    }

    /** A halted task and another, in a scheduled pool; strategy pct. */
    @Test
    public void haltedTaskScheduledPoolPct() throws Exception {
        haltedPoolTask("pct", true);
    }

    /** A halted task and another, in a scheduled pool; trust refuses a task that has to wait. */
    @Test
    public void haltedTaskScheduledPoolTrust() {
        waitsForAScheduledWorker(false);
    }

    /** A serializable method reference on what is no thread is not refused; strategy random. */
    @Test
    public void serializableReferencesRandom() throws Exception {
        int before = InterruptPrograms.Rings.count();
        int iterations = passes("random", InterruptPrograms::usesSerializableReferences);
        assertEquals(2 * iterations, InterruptPrograms.Rings.count() - before, "calls");
    }

    /** A serializable method reference on an object through an interface can be read back. */
    @Test
    public void serializableReferenceOnObjectOutsideACheck() throws Exception {
        int before = InterruptPrograms.Rings.count();
        Object read = readBack(InterruptPrograms.serializableReferenceOnObject());
        assertEquals(0, InterruptPrograms.Rings.count() - before, "calls before the use");
        ((Runnable) read).run();
        assertEquals(1, InterruptPrograms.Rings.count() - before, "calls");
    }

    /** A serializable method reference on its argument through an interface can be read back. */
    @Test
    @SuppressWarnings("unchecked")
    public void serializableReferenceOnArgumentOutsideACheck() throws Exception {
        int before = InterruptPrograms.Rings.count();
        Object read = readBack(InterruptPrograms.serializableReferenceOnArgument());
        ((Consumer<InterruptPrograms.Stoppable>) read)
                .accept(new InterruptPrograms.SerializableBell());
        assertEquals(1, InterruptPrograms.Rings.count() - before, "calls");
    }

    /** Outside a check the instrumented call interrupts the object it is made on. */
    @Test
    public void directCallOutsideACheck() {
        assertTrue(InterruptPrograms.interruptsCurrentThread(), "interrupted");
    }

    /** Outside a check the instrumented method reference interrupts the object it gets. */
    @Test
    public void referenceOnCurrentThreadOutsideACheck() {
        assertTrue(InterruptPrograms.interruptsCurrentThreadByReference(), "interrupted");
    }

    /** Outside a check the instrumented method reference interrupts a waiting thread. */
    @Test
    public void referenceOutsideACheck() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        InterruptPrograms.PlainThread waiting =
                new InterruptPrograms.PlainThread(
                        () -> {
                            try {
                                never.await(30, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                interrupted.set(true);
                            }
                        });
        waiting.setDaemon(true);
        waiting.start();
        InterruptPrograms.interrupter().accept(waiting);
        waiting.join(10_000L);
        assertFalse(waiting.isAlive(), "the thread still waits");
        assertTrue(interrupted.get(), "the thread was interrupted");
    }
}
