package org.mpi_sws.jmc.runtime;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

/**
 * Hand-made programs for the profiler-on tests of {@link RegionProfilerOnTest}. Each runs in a JVM
 * of its own, started with {@code -Djmc.regions=true} and {@code -Djmc.regions.out=<file>}: the
 * profiler's switch is read when the class loads, and its totals are per JVM.
 *
 * <p>All but the Must program run under {@link Script}, a strategy that answers each scheduling
 * request from a fixed list per iteration, so that every decision, and hence every count, is
 * derived by hand in {@link RegionProfilerOnTest}. The step of a site call runs on the calling
 * thread; the scripted strategy sleeps before each answer, so that a task whose future the step of
 * another thread completes is parked by then; a wait that must find its future complete is made so
 * by a longer sleep of the waiter (or by a decision that chooses the deciding thread's own task).
 *
 * <p>Except in {@link #leftovers()}, whose late thread is not parked in the runtime, the order of
 * events across threads is made by sleeps ({@link #ANSWER_SLEEP_MS}, {@link #LATE_MS}), not by
 * latches: the order that matters is between a thread parking inside the
 * runtime (or reaching its next runtime call) and another thread's next step, and neither
 * has a point a latch could wait on without becoming a runtime call itself. The sleeps are long
 * against a park or a decision on an idle machine; on a heavily loaded machine a count can differ,
 * and a test failure there may be a false alarm (rerun on an idle machine before reading it).
 */
public final class RegionProfilerPrograms {

    /** Answer: choose the block-execution path. */
    static final long BLOCK_EXEC = -1;
    /** Answer: return no task for all the scheduler's tries of one take. */
    static final long IDLE = -2;
    /** Answer: throw from {@code nextTask}. */
    static final long THROW = -3;
    /** Answer base: {@code BLOCK_TASK - id} blocks the task {@code id}. */
    static final long BLOCK_TASK = -100;
    /** The scheduler's tries per take (the runtime's default). */
    static final int TRIES = 10;
    /** The strategy's sleep before each answer, in milliseconds. */
    static final long ANSWER_SLEEP_MS = 20;
    /** A waiter's sleep that outlasts a decision, in milliseconds. */
    static final long LATE_MS = 300;

    private RegionProfilerPrograms() {}

    /** Iterations run by {@link #leftovers()}. */
    static final AtomicInteger LEFTOVER_RUNS = new AtomicInteger();

    /** Set when the scripted strategy threw (the step that called it failed). */
    static final AtomicBoolean THREW = new AtomicBoolean();

    /** Set when the scripted strategy gave the last answer of an iteration's script. */
    static final AtomicBoolean ANSWERED_ALL = new AtomicBoolean();

    /** A strategy that answers from a script per iteration. */
    static final class Script implements SchedulingStrategy {
        private final long[][] script;
        private int iteration;
        private int pos;
        private int nulls;

        Script(long[]... script) {
            this.script = script;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            this.iteration = iteration;
            this.pos = 0;
            this.nulls = 0;
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {}

        @Override
        public SchedulingChoice<?> nextTask() {
            try {
                Thread.sleep(ANSWER_SLEEP_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            long[] s = script[Math.min(iteration, script.length - 1)];
            if (pos >= s.length) {
                throw new IllegalStateException("script of iteration " + iteration + " exhausted");
            }
            long a = s[pos];
            if (a == IDLE) {
                if (++nulls == TRIES) {
                    nulls = 0;
                    pos++;
                }
                return null;
            }
            pos++;
            if (pos == s.length) {
                ANSWERED_ALL.set(true);
            }
            if (a == THROW) {
                THREW.set(true);
                throw new IllegalStateException("scripted failure");
            }
            if (a == BLOCK_EXEC) {
                return SchedulingChoice.blockExecution();
            }
            if (a <= BLOCK_TASK) {
                return SchedulingChoice.blockTask(BLOCK_TASK - a);
            }
            return SchedulingChoice.task(a);
        }

        @Override
        public void resetIteration(int iteration) {}

        @Override
        public void teardown(JmcModelCheckerReport report) {}
    }

    /**
     * Runs one program.
     *
     * @param args the program's name
     * @throws Exception on a harness failure
     */
    public static void main(String[] args) throws Exception {
        String name = args[0];
        String report = "build/region-on/" + name + "-report";
        switch (name) {
            case "startJoin" -> check(name, report, 2, new Script(
                    new long[] {1, 2, 1, 2, 1, 1},
                    new long[] {1, 1, 2, 2, 1, 1}), RegionProfilerPrograms::startJoin);
            case "block" -> check(name, report, 1, new Script(
                    new long[] {1, 2, BLOCK_EXEC},
                    new long[] {1, 2, BLOCK_TASK - 2, 1, 1, 1}), RegionProfilerPrograms::block);
            case "resetCrossing" -> check(name, report, 2, new Script(
                    new long[] {1, 1}), RegionProfilerPrograms::resetCrossing);
            case "early" -> check(name, report, 2, new Script(
                    new long[] {1, 1, 2, 1, IDLE, 3, 4, 1}), RegionProfilerPrograms::early);
            case "stopRunning" -> check(name, report, 1, new Script(
                    new long[] {1, 2, BLOCK_EXEC},
                    new long[] {1, 2, 3, IDLE, 1}), RegionProfilerPrograms::stopRunning);
            case "leftovers" -> check(name, report, 2, new Script(
                    new long[] {1}), RegionProfilerPrograms::leftovers);
            case "loopThrow" -> stuck(name, report, new Script(new long[] {1, THROW}));
            case "loopBogus" -> stuck(name, report, new Script(new long[] {1, 99}));
            case "must" -> must(name, report);
            default -> throw new IllegalArgumentException(name);
        }
        System.out.println("PROGRAM " + name + " done");
    }

    private static void check(String name, String report, int iterations, Script s,
            JmcFunctionalTestTarget.Target body) throws Exception {
        JmcModelChecker jmc = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .numIterations(iterations).strategyConstructor(c -> s).reportPath(report)
                .timeout(Duration.ofSeconds(120)).build());
        jmc.check(new JmcFunctionalTestTarget(name, body));
    }

    /**
     * A scripted program whose last step fails by an exception (the strategy's, or one inside the
     * decision): the program's main task then waits for a future that nothing completes, so the
     * checker cannot finish; the result block is written once the script has given its last answer
     * (and the step has thrown), and the JVM exits.
     */
    private static void stuck(String name, String report, Script s) throws Exception {
        Thread t = new Thread(() -> {
            try {
                check(name, report, 1, s, JmcRuntime::yield);
            } catch (Exception e) {
                System.out.println("PROGRAM checker ended: " + e);
            }
        }, "checker");
        t.setDaemon(true);
        t.start();
        // The second step fails; then the block is written from here.
        long deadline = System.nanoTime() + 60_000_000_000L;
        while (System.nanoTime() < deadline) {
            Thread.sleep(200);
            if (THREW.get() || ANSWERED_ALL.get()) {
                break;
            }
        }
        Thread.sleep(500);
        RegionProfiler.end(report);
        System.out.println("PROGRAM " + name + " done");
        System.exit(0);
    }

    /**
     * Main starts a child that yields once, then joins it: one start, two join yields, one end
     * yield (see the derivation in the test).
     */
    private static void startJoin() {
        JmcThread c = new JmcThread(JmcRuntime::yield);
        c.start();
        try {
            c.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * As {@link #startJoin()}, but the child, stopped by the block-execution path, yields once more
     * before it unwinds: in stop-all mode that wait finds no future.
     */
    private static void block() {
        JmcThread c = new JmcThread(() -> {
            try {
                JmcRuntime.yield();
            } catch (HaltExecutionException e) {
                JmcRuntime.yield();
                throw e;
            }
        });
        c.start();
        try {
            c.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Main starts a child that stays parked at its first yield, sleeps so that the child is
     * parked, then arms a thread start of its own that no child takes, and completes its own
     * pending future by a termination. The reset ends the child's wait and finds the start
     * pending.
     */
    private static void resetCrossing() {
        JmcThread c = new JmcThread(JmcRuntime::yield);
        c.start();
        sleep(LATE_MS);
        JmcRuntime.pause(1L);
        JmcRuntime.terminate(1L);
    }

    /**
     * Three children started by hand (plain threads), as JmcThread starts one: main pauses, starts
     * the thread and waits. For the first, main reaches its wait only after the decision
     * completed its future. The second and third are started under one pause of main; the third
     * makes its first runtime call only after a delay, and the scheduler finds no task for the
     * second's first yield.
     */
    private static void early() {
        Long a = JmcRuntime.addNewTask();
        Thread ta = child(a, 0);
        JmcRuntime.pause(1L);
        ta.start();
        sleep(LATE_MS);
        JmcRuntime.wait(Long.valueOf(1L));
        JmcRuntime.yield();
        Long b = JmcRuntime.addNewTask();
        Long c = JmcRuntime.addNewTask();
        Thread tb = child(b, 0);
        Thread tc = child(c, 2 * LATE_MS);
        JmcRuntime.pause(1L);
        tb.start();
        tc.start();
        JmcRuntime.wait(Long.valueOf(1L));
        join(ta);
        join(tb);
        join(tc);
    }

    /**
     * Two children started by hand under one pause of main. The first, once resumed, runs without
     * a pending future for a while (it sleeps); the second makes its first runtime call only after
     * a delay. A block-execution choice at the second's first yield stops the second; its end then
     * runs a step in stop-all mode, whose stop takes the first child, running and without a future:
     * a stop that completes nothing. The first child's end then stops main.
     * A child stopped at its first yield ends without its finish event.
     */
    private static void stopRunning() {
        Long b = JmcRuntime.addNewTask();
        Long c = JmcRuntime.addNewTask();
        Thread tb = known(() -> {
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.START_EVENT)
                    .taskId(b).param("startedBy", 1L).build());
            JmcRuntime.yield(b);
            sleep(2 * LATE_MS);
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.FINISH_EVENT)
                    .taskId(b).build());
            JmcRuntime.join(b);
        });
        Thread tc = known(() -> {
            sleep(LATE_MS);
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.START_EVENT)
                    .taskId(c).param("startedBy", 1L).build());
            try {
                JmcRuntime.yield(c);
                JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.FINISH_EVENT)
                        .taskId(c).build());
            } catch (HaltExecutionException e) {
                // stopped: end without the finish event
            }
            JmcRuntime.join(c);
        });
        JmcRuntime.pause(1L);
        tb.start();
        tc.start();
        JmcRuntime.wait(Long.valueOf(1L));
        join(tb);
        join(tc);
    }

    /**
     * Leftovers of an iteration, in two iterations. In the first, main adds a task and pauses it (a
     * pending future that no thread will wait on, and a thread start armed that no child takes),
     * then starts a carrier thread of the first iteration's generation that makes its first runtime
     * call only in the second iteration, and returns. In the second, main waits until the carrier has
     * ended: the carrier is left over at its first runtime call; it catches the exit once and calls the
     * runtime again.
     */
    private static void leftovers() {
        if (LEFTOVER_RUNS.getAndIncrement() == 0) {
            Long c = JmcRuntime.addNewTask();
            JmcRuntime.pause(c);
            lateCarrier = new LateCarrier(c);
            lateCarrier.start();
        } else {
            SECOND_ITERATION.countDown();
            try {
                lateCarrier.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final CountDownLatch SECOND_ITERATION = new CountDownLatch(1);
    private static volatile Thread lateCarrier;

    /** A thread that carries the generation current at its construction and enters the runtime late. */
    private static final class LateCarrier extends Thread implements GenerationCarrier {
        private final long generation = Generation.current();
        private final Long task;

        LateCarrier(Long task) {
            this.task = task;
        }

        @Override
        public long carriedGeneration() {
            return generation;
        }

        @Override
        public void run() {
            try {
                SECOND_ITERATION.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            try {
                JmcRuntime.updateEvent(startEvent());
            } catch (LeftoverThreadExit first) {
                try {
                    JmcRuntime.updateEvent(startEvent());
                } catch (LeftoverThreadExit second) {
                    // left over: ends here
                }
            }
        }

        private JmcRuntimeEvent startEvent() {
            return new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.START_EVENT).taskId(task)
                    .param("startedBy", 1L).build();
        }
    }

    /** A plain thread that the runtime knows as one of this execution, as it knows a {@code JmcThread}. */
    private static Thread known(Runnable body) {
        long generation = Generation.current();
        return new Thread(() -> {
            long before = Generation.carry(generation);
            try {
                body.run();
            } finally {
                Generation.restore(before);
            }
        });
    }

    /** A plain thread that, after a delay, runs a task's start, first yield, finish and end. */
    private static Thread child(Long id, long delayMs) {
        return known(() -> {
            sleep(delayMs);
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.START_EVENT)
                    .taskId(id).param("startedBy", 1L).build());
            JmcRuntime.yield(id);
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.FINISH_EVENT)
                    .taskId(id).build());
            JmcRuntime.join(id);
        });
    }

    /** A message of the Must program. */
    record Note() implements MpMessage {}

    /**
     * The Must program: main spawns a receiver with one blocking receive, sends it one message and
     * awaits it.
     */
    private static void must(String name, String report) throws Exception {
        MustStrategy s = new MustStrategy(1L, report);
        JmcModelCheckerReport r = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("must").strategyConstructor(c -> s).numIterations(0)
                .timeout(Duration.ofSeconds(120)).seed(1L).reportPath(report).build())
                .check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(() -> {
                    MpProcess.Handle rcv = MpProcess.spawn("receiver",
                            () -> Channel.recv(CommunicationModel.P2P, m -> m instanceof Note));
                    Channel.send(CommunicationModel.P2P, rcv.tid(), new Note());
                    rcv.await();
                })));
        System.out.println("PROGRAM iterations=" + r.getTotalIterations() + " complete="
                + s.distinctCompleteGraphs() + " blocked=" + s.distinctBlockedGraphs());
    }

    private static void join(Thread t) {
        try {
            t.join(10_000);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
