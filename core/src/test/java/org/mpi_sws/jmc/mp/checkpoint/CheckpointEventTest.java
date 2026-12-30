package org.mpi_sws.jmc.mp.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Ck;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Program;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointRecorder.Entry;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.fixtures.export.J1Fixture.V;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.mp.DeclaredState;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The event raised under a strategy that implements {@code CheckpointAware} (plan/ind/cav/DESIGN-A.md 2.1). Derived
 * before the implementation was read, with {@link CheckpointRecorder} as the strategy.
 *
 * <p>A yield is observed so. {@code JmcRuntime.yield} pauses the task and enables the scheduler thread, which calls
 * {@code nextTask()} and then resumes the chosen task; one task runs at a time. So the log of events and choices is
 * totally ordered, and a call that yields leaves a choice right after its event. The call must leave none.
 *
 * <p>Expected with {@code usesCheckpoints()} true:
 * <ul>
 *   <li>one {@code MP_CHECKPOINT_EVENT} per call, in call order, with the caller's task id, on the caller's thread,
 *       and with a {@code DeclaredState} holding the very object passed as parameter {@code state} (also {@code null});
 *   <li>the entry after it belongs to the same task and is no choice (all programs here call another API function,
 *       return, or checkpoint again after a call; none calls it between a create and a start);
 *   <li>without the checkpoint events the log is that of the program without calls: no yield, no other event.
 * </ul>
 * With {@code usesCheckpoints()} false: no checkpoint event, and the log of the program without calls.
 */
class CheckpointEventTest {

    private static final String REPORT = "build/test-results/checkpoint-event";
    private static final int N = 50;
    private static final long SEED = 7L;

    private record Call(long task, Thread thread, Object state) {}

    private static CheckpointRecorder run(boolean uses, int iterations, Runnable body) throws Exception {
        CheckpointRecorder s = new CheckpointRecorder(uses, SEED, REPORT);
        JmcModelCheckerReport r = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                .strategyConstructor(c -> s).numIterations(iterations).seed(SEED).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("checkpoint-event", body::run));
        assertEquals(iterations, r.getTotalIterations(), "iterations");
        return s;
    }

    private static List<String> texts(List<Entry> log) {
        return log.stream().map(Entry::text).toList();
    }

    private static List<String> withoutCheckpoints(List<Entry> log) {
        return log.stream().filter(e -> !e.isCheckpoint()).map(Entry::text).toList();
    }

    /** Notes each call before making it. Only one task runs at a time, so the plain list is safe. */
    private static Ck noting(List<Call> calls) {
        List<Object> states = CheckpointPrograms.fixedStates();
        return () -> {
            for (Object state : states) {
                calls.add(new Call(MpProcess.self().raw(), Thread.currentThread(), state));
                MpProcess.checkpoint(state);
            }
            Object fresh = new CheckpointPrograms.Phase("call", calls.size(), List.of());
            calls.add(new Call(MpProcess.self().raw(), Thread.currentThread(), fresh));
            MpProcess.checkpoint(fresh);
        };
    }

    /**
     * The whole log of a one-task program, by hand. The runtime reports main's start and yields; a send and a receive
     * are one event and one yield each; main's end is one event without a yield.
     */
    @Test
    void mainOnly_exactLog() throws Exception {
        CheckpointRecorder s = run(true, 1, () -> {
            MpProcess.checkpoint("a");
            MpProcess.checkpoint("b");
            Channel.send(CommunicationModel.P2P, MpProcess.self(), new V(1));
            MpProcess.checkpoint("c");
            Channel.recv(CommunicationModel.P2P);
            MpProcess.checkpoint("d");
        });
        assertEquals(List.of("START_EVENT 1", "NEXT 1", "MP_CHECKPOINT_EVENT 1", "MP_CHECKPOINT_EVENT 1",
                "MP_SEND_EVENT 1", "NEXT 1", "MP_CHECKPOINT_EVENT 1", "MP_RECV_REQUEST_EVENT 1", "NEXT 1",
                "MP_CHECKPOINT_EVENT 1", "FINISH_EVENT 1"), texts(s.log()));
        assertEquals(List.of("a", "b", "c", "d"), s.checkpoints().stream().map(Entry::state).toList());
    }

    private static void oneEventPerCall(Program p) throws Exception {
        List<Call> calls = new ArrayList<>();
        Ck ck = noting(calls);
        List<Entry> log = run(true, N, () -> p.body().run(ck)).log();
        List<Entry> events = log.stream().filter(Entry::isCheckpoint).toList();
        assertTrue(calls.stream().map(Call::task).distinct().count() > 1, "main and processes called");
        assertEquals(calls.size(), events.size(), "one event per call");
        for (int i = 0; i < calls.size(); i++) {
            assertEquals(calls.get(i).task(), events.get(i).task(), "task of call " + i);
            assertSame(calls.get(i).thread(), events.get(i).thread(), "thread of call " + i);
            assertTrue(events.get(i).hasState(), "parameter state of call " + i);
            assertTrue(events.get(i).held(), "a DeclaredState in call " + i);
            // Not assertSame: its failure message would call toString of the state.
            assertTrue(calls.get(i).state() == events.get(i).state(), "the state passed by call " + i);
        }
        for (int i = 0; i < log.size(); i++) {
            if (log.get(i).isCheckpoint()) {
                Entry next = log.get(i + 1);
                assertNotEquals(null, next.type(), "a scheduling choice right after checkpoint entry " + i);
                assertEquals(log.get(i).task(), next.task(), "the entry after checkpoint entry " + i);
            }
        }
        List<Entry> plain = run(true, N, () -> p.body().run(CheckpointPrograms.off())).log();
        assertEquals(texts(plain), withoutCheckpoints(log), "the rest of the log");
    }

    @Test
    void aware_nondet_oneEventPerCall() throws Exception {
        oneEventPerCall(CheckpointPrograms.nondet());
    }

    @Test
    void aware_loop_oneEventPerCall() throws Exception {
        oneEventPerCall(CheckpointPrograms.nsrn(3, CommunicationModel.ASYN));
    }

    @Test
    void aware_mainLoop_oneEventPerCall() throws Exception {
        oneEventPerCall(CheckpointPrograms.mainLoop());
    }

    @Test
    void awareNotUsing_noEvent() throws Exception {
        Program p = CheckpointPrograms.nondet();
        List<Call> calls = new ArrayList<>();
        Ck ck = noting(calls);
        CheckpointRecorder with = run(false, N, () -> p.body().run(ck));
        assertTrue(calls.size() > N, "the calls were made");
        assertEquals(0, with.checkpoints().size(), "checkpoint events");
        CheckpointRecorder plain = run(false, N, () -> p.body().run(CheckpointPrograms.off()));
        assertEquals(texts(plain.log()), texts(with.log()), "the log");
    }

    // ------------------------------------------------------------------ the active-run rule (Revision 4, 2.1, D11)

    private static CheckpointRecorder run(CheckpointRecorder s, int iterations, Runnable body) throws Exception {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                .strategyConstructor(c -> s).numIterations(iterations).seed(SEED).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("checkpoint-event", body::run));
        return s;
    }

    /**
     * {@code JmcRuntime.strategy()} still answers the strategy of an ended run. A strategy that answers false from its
     * tear-down on gets one event per iteration of its run and none for the calls after it, on any thread.
     */
    @Test
    void afterARun_strategyObeyingTheRule_getsNoEvent() throws Exception {
        CheckpointRecorder s = run(new RunScopedRecorder(SEED, REPORT), 3, () -> MpProcess.checkpoint("inside"));
        assertEquals(3, s.checkpoints().size(), "one event per iteration");
        List<String> before = texts(s.log());
        MpProcess.checkpoint("outside");
        Throwable[] thrown = {null};
        Thread t = new Thread(() -> MpProcess.checkpoint("outside, another thread"));
        t.setUncaughtExceptionHandler((x, e) -> thrown[0] = e);
        t.start();
        t.join();
        assertEquals(null, thrown[0], "the call on another thread");
        assertEquals(before, texts(s.log()), "the log after the run");
    }

    /** The strategy is installed, its first iteration has not begun, it answers false: no event for the call. */
    @Test
    void beforeTheFirstIteration_strategyObeyingTheRule_getsNoEvent() throws Exception {
        boolean[] called = {false};
        CheckpointRecorder s = run(new RunScopedRecorder(SEED, REPORT) {
            @Override
            protected void beforeFirstIteration() {
                assertSame(this, JmcRuntime.strategy(), "the strategy is installed");
                MpProcess.checkpoint("early");
                called[0] = true;
            }
        }, 1, () -> MpProcess.checkpoint("inside"));
        assertTrue(called[0], "the early call returned");
        assertEquals(List.of("inside"), s.checkpoints().stream().map(Entry::state).toList(), "states received");
    }

    /**
     * A strategy that breaks the rule by answering true after its run does not get the event of a later call: the
     * runtime refuses an event outside a check, with the operation in the text.
     */
    @Test
    void afterARun_strategyBreakingTheRule_theCallIsRefused() throws Exception {
        CheckpointRecorder s = new CheckpointRecorder(true, SEED, REPORT) {
            @Override
            public boolean usesCheckpoints() {
                return true;
            }
        };
        try {
            run(s, 1, () -> MpProcess.checkpoint("inside"));
            List<String> before = texts(s.log());
            JmcUnsupportedFeatureException e =
                    assertThrows(JmcUnsupportedFeatureException.class, () -> MpProcess.checkpoint("outside"));
            assertEquals("not supported outside a check: the operation of a MP_CHECKPOINT_EVENT in instrumented code",
                    e.getMessage());
            assertEquals(before, texts(s.log()), "the log after the run");
            assertEquals(List.of("inside"), s.checkpoints().stream().map(Entry::state).toList(), "states received");
        } finally {
            // Do not leave a strategy that breaks the rule to the next test of this JVM.
            run(true, 1, () -> { });
        }
    }

    // ------------------------------------------------------------------ the holder (Revision 4, 2.1, D15)

    /** A state that counts every use of its {@code Object} methods, and then throws if so asked. */
    private static final class Touchy {
        private final AtomicInteger uses = new AtomicInteger();
        private final boolean throwing;

        Touchy(boolean throwing) {
            this.throwing = throwing;
        }

        private void used() {
            uses.incrementAndGet();
            if (throwing) {
                throw new IllegalStateException("a method of a declared state was called");
            }
        }

        @Override
        public boolean equals(Object o) {
            used();
            return this == o;
        }

        @Override
        public int hashCode() {
            used();
            return 1;
        }

        @Override
        public String toString() {
            used();
            return "touchy";
        }
    }

    /** Keeps the formatted messages, so that every parameter of a logged message is turned into text. */
    private static final class Capture extends AbstractAppender {
        private final List<String> messages = Collections.synchronizedList(new ArrayList<>());

        Capture() {
            super("checkpoint-capture", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            messages.add(event.getMessage().getFormattedMessage());
        }
    }

    /** Runs {@code body} with the runtime's logger at {@code level}; returns its formatted messages. */
    private static List<String> logged(Level level, Executable body) throws Throwable {
        String name = JmcRuntime.class.getName();
        Level previous = LogManager.getLogger(name).getLevel();
        Configurator.setLevel(name, level);
        Logger core = (Logger) LogManager.getLogger(name);
        Capture capture = new Capture();
        capture.start();
        core.addAppender(capture);
        try {
            body.execute();
        } finally {
            core.removeAppender(capture);
            capture.stop();
            Configurator.setLevel(name, previous);
        }
        return List.copyOf(capture.messages);
    }

    /** The holder: a final class, one field, which is the state itself, and one text for all states. */
    @Test
    void declaredState_oneField_constantText() {
        assertTrue(Modifier.isFinal(DeclaredState.class.getModifiers()), "final");
        assertEquals(1, CheckpointRecorder.holderFields().size(), "fields");
        Touchy counting = new Touchy(false);
        Touchy throwing = new Touchy(true);
        String text = new DeclaredState("a").toString();
        for (Object state : Arrays.asList(null, "b", List.of(1, 2), counting, throwing)) {
            DeclaredState d = new DeclaredState(state);
            assertTrue(CheckpointRecorder.unwrap(d) == state, "the state itself is held");
            assertEquals(text, d.toString(), "the text does not depend on the state");
        }
        assertEquals(0, counting.uses.get() + throwing.uses.get(), "uses of the states");
    }

    /**
     * With debug logging on, the runtime turns every event into text. The states' own methods are never used, and the
     * strategy gets the states. The captured message shows that the event was formatted.
     */
    @Test
    void debugLogging_neverTouchesTheState() throws Throwable {
        Touchy counting = new Touchy(false);
        Touchy throwing = new Touchy(true);
        CheckpointRecorder s = new RunScopedRecorder(SEED, REPORT);
        List<String> messages = logged(Level.DEBUG, () -> run(s, 1, () -> {
            MpProcess.checkpoint(counting);
            MpProcess.spawn("p", () -> MpProcess.checkpoint(throwing)).await();
        }));
        assertEquals(2, messages.stream().filter(m -> m.startsWith("Updating event: ")
                && m.contains("MP_CHECKPOINT_EVENT")).count(), "checkpoint events formatted by the runtime");
        assertEquals(0, counting.uses.get(), "uses of the counting state");
        assertEquals(0, throwing.uses.get(), "uses of the throwing state");
        List<Entry> events = s.checkpoints();
        assertEquals(2, events.size(), "events");
        assertTrue(events.get(0).state() == counting && events.get(1).state() == throwing, "the states received");
    }

    /** A strategy that fails on the event: the runtime logs the event as an error, again without using the state. */
    @Test
    void failedDelivery_neverTouchesTheState() throws Throwable {
        Touchy counting = new Touchy(false);
        CheckpointRecorder s = new RunScopedRecorder(SEED, REPORT) {
            @Override
            protected void onCheckpoint() {
                throw new IllegalStateException("the strategy fails");
            }
        };
        List<String> messages = logged(Level.ERROR, () -> {
            JmcCheckerException e = assertThrows(JmcCheckerException.class,
                    () -> run(s, 1, () -> MpProcess.checkpoint(counting)));
            assertTrue(String.valueOf(e.getMessage()).contains("the strategy fails"), "the run's failure: " + e);
        });
        assertEquals(1, messages.stream().filter(m -> m.startsWith("Failed to update event: ")
                && m.contains("MP_CHECKPOINT_EVENT")).count(), "the failed event formatted by the runtime");
        assertEquals(0, counting.uses.get(), "uses of the state");
    }
}
