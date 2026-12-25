package org.mpi_sws.jmc.mp.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.cli.AssertionsAsErrTest;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * A failed {@code JmcAssert.check} inside a receive guard, under {@code must} with failed assertions summarised, in
 * this JVM. A guard that {@code must} evaluates inside {@code nextTask} runs on the thread that called the scheduler
 * site, a process thread or not; on either, the failed check is the guard's fault and no process reports it.
 */
class GuardAssertionInJvmTest {

    /** Task id of {@code a}, written by {@code a} before it sends. */
    static volatile Long senderTask;

    /** The thread of {@code a}, written by {@code a} before it sends. */
    static volatile Thread senderThread;

    /** One event seen by the strategy. */
    record Seen(JmcRuntimeEvent.Type type, Long task, boolean inNextTask, Object assertion, Object caught) {}

    /**
     * Main spawns {@code b} then {@code a} and awaits both; {@code b} receives a value under a guard that fails a
     * check, {@code a} sends one value to {@code b}.
     */
    public static final class Program implements MpProgram {

        /**
         * Creates the program.
         *
         * @param args ignored
         */
        public Program(String... args) {}

        @Override
        public void run() {
            CommunicationModel m = CommunicationModel.P2P;
            MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.recv(m, AssertionsAsErrTest.Value.class, v -> {
                JmcAssert.check(false, "guard check");
                return true;
            }));
            MpProcess.Handle a = MpProcess.spawn("a", () -> {
                senderTask = JmcRuntime.currentTask();
                senderThread = Thread.currentThread();
                Channel.send(m, b.tid(), new AssertionsAsErrTest.Value(1));
            });
            b.await();
            a.await();
        }

        @Override
        public String programName() {
            return "guard-assertion";
        }

        @Override
        public String size() {
            return "1";
        }

        @Override
        public CommunicationModel model() {
            return CommunicationModel.P2P;
        }

        @Override
        public List<String> rolesInSpawnOrder() {
            return List.of("b", "a");
        }

        @Override
        public List<String> visibleRoles() {
            return List.of("b", "a");
        }
    }

    /**
     * {@code must}, recording every event it is given and whether it came from inside {@code nextTask}, and where the
     * run's first fault was recorded: inside {@code nextTask} or inside {@code updateEvent}, and on which thread.
     */
    static final class Recording extends MustStrategy {
        final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
        private volatile boolean inNextTask;
        volatile String faultIn;
        volatile Thread faultThread;

        Recording(String path, MpProgram p) {
            super(1L, path, p.rolesInSpawnOrder(), p.visibleRoles());
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            inNextTask = true;
            boolean before = failureKind() != null;
            try {
                return super.nextTask();
            } finally {
                inNextTask = false;
                if (!before && failureKind() != null && faultIn == null) {
                    faultIn = "nextTask";
                    faultThread = Thread.currentThread();
                }
            }
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            Object assertion = null;
            Object caught = null;
            if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT) {
                assertion = event.getParam("assertion");
                caught = event.getParam("caughtAssertion");
            }
            seen.add(new Seen(event.getType(), event.getTaskId(), inNextTask, assertion, caught));
            boolean before = failureKind() != null;
            try {
                super.updateEvent(event);
            } finally {
                if (!inNextTask && !before && failureKind() != null && faultIn == null) {
                    faultIn = "updateEvent";
                    faultThread = Thread.currentThread();
                }
            }
        }
    }

    /** Runs the program under {@code must} with failed assertions summarised; returns what was thrown, or null. */
    private static Throwable check(MpProgram p, Recording s, String path) {
        s.setAssertionsAsErr(true);
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                    .strategyType("must")
                    .strategyConstructor(c -> s)
                    .numIterations(100)
                    .seed(1L)
                    .reportPath(path)
                    .build();
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(p.getClass().getName(), p::run));
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /**
     * The guard of {@code AssertionsAsErrTest}'s mode {@code guard} ({@code c}'s receive, whose guard fails a check)
     * is evaluated inside {@code nextTask}, in the scheduling step of main's await, on main's thread, which is no
     * process thread: the assertion report does nothing, no {@code MP_ASSERT_FAILED_EVENT} is raised, and the run
     * ends with the guard fault, as before the step ran on program threads.
     */
    @Test
    void assertionsAsErrGuardMode_guardRunsInNextTaskOnMain_noAssertionReport() {
        AssertionsAsErrTest.Asserts p = new AssertionsAsErrTest.Asserts("guard");
        String path = "build/test-results/guard-assertion-in-jvm/asserts-guard";
        Recording s = new Recording(path, p);
        Throwable thrown = check(p, s, path);
        List<Seen> all = List.copyOf(s.seen);
        String trace = all + " / thrown: " + thrown + " / fault in " + s.faultIn + " on " + s.faultThread;
        assertNotNull(thrown, trace);
        assertTrue(String.valueOf(thrown.getMessage()).contains("the guard failed"), trace);
        assertEquals("nextTask", s.faultIn, trace);
        assertTrue(s.faultThread != null && !(s.faultThread instanceof MpThread), trace);
        assertTrue(all.stream().noneMatch(e -> e.type() == JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT), trace);
    }

    /**
     * The step that evaluates {@code b}'s guard is the one of {@code a}'s end, on {@code a}'s thread, a process
     * thread. The failed check inside the guard is the guard's fault, not {@code a}'s failed assertion: no {@code
     * MP_ASSERT_FAILED_EVENT} is raised, {@code a}'s thread remembers no reported assertion, and {@code a}'s {@code
     * FINISH_EVENT} carries no assertion. The guard fault ends the run.
     */
    @Test
    void guardFailsACheck_mustSummarising_reportedByNoProcess() throws Exception {
        senderTask = null;
        senderThread = null;
        Program p = new Program();
        String path = "build/test-results/guard-assertion-in-jvm";
        Recording s = new Recording(path, p);
        Throwable thrown = check(p, s, path);
        List<Seen> all = List.copyOf(s.seen);
        String trace = all + " / thrown: " + thrown + " / fault in " + s.faultIn + " on " + s.faultThread;
        assertNotNull(thrown, "the guard fault fails the run: " + trace);
        assertTrue(String.valueOf(thrown).contains("the receive guard of process"), trace);
        assertNotNull(senderTask, trace);
        assertEquals("nextTask", s.faultIn, "the guard ran inside a scheduling step: " + trace);
        assertSame(senderThread, s.faultThread, "on a's thread: " + trace);
        assertTrue(all.stream().noneMatch(e -> e.type() == JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT),
                "no process reports the guard's failed check: " + trace);
        List<Seen> finishA = all.stream()
                .filter(e -> e.type() == JmcRuntimeEvent.Type.FINISH_EVENT && senderTask.equals(e.task())).toList();
        assertEquals(1, finishA.size(), trace);
        assertEquals(Boolean.FALSE, finishA.get(0).caught(), trace);
        assertEquals(Boolean.FALSE, finishA.get(0).assertion(), trace);
        assertTrue(senderThread instanceof MpThread, String.valueOf(senderThread));
        Field f = MpThread.class.getDeclaredField("reportedAssertion");
        f.setAccessible(true);
        assertNull(f.get(senderThread), "a remembers no reported assertion: " + trace);
    }
}
