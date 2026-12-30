package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.scheduling.Scheduler;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Calls of JMC by a plain thread that has ended when the live threads are compared, so that only the call itself can
 * show it ({@link RunControl#noteCaller}). The thread catches whatever the call throws. Each case is one call at one
 * place, in a JVM of its own:
 *
 * <pre>
 * inside   while the process that started the thread runs, and waits for its end
 * step     in a scheduling step, where the runtime has no current task; the engine waits for the end of the thread
 * race     the same without help of the engine: the thread waits until there is no current task
 * closed   after the gate has closed; by a thread that lived before the run, since another one is found by the
 *          comparison. The call comes before the verdict or not
 * late     the same after the verdict is latched
 * </pre>
 */
class PlainCallTest {

    private static final String RESULT = "PLAIN-CALL ";
    /** Only {@link RunControl#noteCaller} gives this text; an event of a plain thread gives CALLER with another one. */
    private static final String NOTED = RESULT + "UNKNOWN CALLER a call of JMC by a thread that is no process; ";
    /** The end of the line in the place "race" if the runtime had no current task before and after the call. */
    private static final String IN_STEP = "in the step";
    /** The caller still runs when the checker looks for such threads, which is before the gate closes. */
    private static final String STILL_RUNS = RESULT + "UNKNOWN REFUSED not supported: a thread that JMC does not"
            + " control still runs at the end of the check (java.lang.Thread \"older\" in " + Child.class.getName()
            + ")";

    private record Msg(int n) implements MpMessage {}

    private static final Tid SELF = Tid.of(2);
    private static final Msg MESSAGE = new Msg(1);
    private static final SymBool CONDITION = SymInt.variable("x").lt(0);

    /** The operations that raise no event, or none if they succeed. */
    private static final Map<String, Runnable> SILENT = new LinkedHashMap<>();
    /** The operations that raise an event or change the state of the run, and {@code self}. */
    private static final Map<String, Runnable> CALLS = new LinkedHashMap<>();
    /** Operations that fail on a {@code null} argument before they do anything of JMC. */
    private static final Map<String, Runnable> NULLS = new LinkedHashMap<>();
    /** Methods of the runtime itself, which are not for programs. */
    private static final Map<String, Runnable> RAW = new LinkedHashMap<>();

    static {
        SILENT.put("check", () -> JmcAssert.check(false));
        SILENT.put("checkWithText", () -> JmcAssert.check(false, "text"));
        SILENT.put("checkOfTrue", () -> JmcAssert.check(true));
        SILENT.put("assumeOfTrue", () -> MpProcess.assume(true));
        SILENT.put("chooseOfOne", () -> Nondet.chooseIndex(1));
        SILENT.put("chooseOfNone", () -> Nondet.choose(List.of()));
        SILENT.put("evalOfConstant", () -> Symbolic.eval(SymBool.of(true)));
        CALLS.put("eval", () -> Symbolic.eval(CONDITION));
        CALLS.put("send", () -> Channel.send(CommunicationModel.ASYN, SELF, MESSAGE));
        CALLS.put("recv", () -> Channel.recv(CommunicationModel.ASYN));
        CALLS.put("tryRecv", () -> Channel.tryRecv(CommunicationModel.ASYN));
        CALLS.put("choose", () -> Nondet.chooseIndex(2));
        CALLS.put("assume", () -> MpProcess.assume(false));
        CALLS.put("create", () -> MpProcess.create("q"));
        CALLS.put("spawn", () -> MpProcess.spawn(() -> { }));
        CALLS.put("checkpoint", () -> MpProcess.checkpoint(0));
        CALLS.put("self", MpProcess::self);
        Class<Msg> none = null;
        NULLS.put("recvOfNoClass", () -> Channel.recv(CommunicationModel.ASYN, none));
        NULLS.put("tryRecvOfNoClass", () -> Channel.tryRecv(CommunicationModel.ASYN, none));
        NULLS.put("shownRecvOfNoClass", () -> Channel.recv(CommunicationModel.ASYN, Visibility.VISIBLE, none));
        NULLS.put("shownTryRecvOfNoClass", () -> Channel.tryRecv(CommunicationModel.ASYN, Visibility.VISIBLE, none));
        NULLS.put("registerOfNoModel", () -> AtomicInteger.create(null, 0));
        RAW.put("rawYield", JmcRuntime::yield);
        RAW.put("rawYieldOfTask", () -> JmcRuntime.yield(2L));
        RAW.put("rawPause", () -> JmcRuntime.pause(2L));
        RAW.put("rawTerminate", () -> JmcRuntime.terminate(2L));
        RAW.put("rawJoin", () -> JmcRuntime.join(2L));
        RAW.put("rawAddNewTask", JmcRuntime::addNewTask);
    }

    static final class Child {

        private static final List<String> CALLED = new ArrayList<>();
        private static volatile CountDownLatch inStep;
        private static volatile Thread caller;
        /** Set in "race" only. */
        private static volatile boolean inTheStep;

        public static void main(String[] args) {
            String place = args[0].substring(0, args[0].indexOf('/'));
            String name = args[0].substring(place.length() + 1);
            Runnable call = List.of(SILENT, CALLS, NULLS, RAW).stream().filter(m -> m.containsKey(name))
                    .findFirst().orElseThrow().get(name);
            String out;
            try {
                ExecutorService older = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "older");
                    t.setDaemon(true);
                    return t;
                });
                older.submit(() -> { }).get();
                if (place.equals("closed")) {
                    // The comparison of the threads takes longer, so there is time for the call.
                    for (int i = 0; i < 300; i++) {
                        plain(PlainCallTest::sleep);
                    }
                }
                Runnable program = () -> MpProcess.create("p").start(() -> body(place, call, older));
                CutoffRun.Options options =
                        CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-plain-calls");
                Verdict v = CutoffRun.run(program, options, control -> new MustStrategy(control) {
                    @Override
                    public SchedulingChoice<?> nextTask() {
                        CountDownLatch waiting = inStep;
                        if (waiting != null) {
                            inStep = null;
                            waiting.countDown();
                            join(caller, 2_000);
                        }
                        return super.nextTask();
                    }
                }).verdict();
                out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail());
            } catch (Throwable t) {
                out = "threw " + t;
            }
            if (place.equals("race")) {
                join(caller, 10_000);
            }
            synchronized (CALLED) {
                System.out.println("\n" + RESULT + out + "; calls before the verdict " + CALLED.size() + " "
                        + CALLED + (inTheStep ? " " + IN_STEP : ""));
            }
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        /** The body of the one process. */
        private static void body(String place, Runnable call, ExecutorService older) {
            RunControl control = (RunControl) JmcRuntime.strategy();
            switch (place) {
                case "inside" -> {
                    join(plain(() -> attempt(control, call)), 10_000);
                    Nondet.chooseIndex(2);
                }
                case "step" -> {
                    CountDownLatch step = new CountDownLatch(1);
                    caller = plain(() -> {
                        await(step);
                        attempt(control, call);
                    });
                    inStep = step;
                    Nondet.chooseIndex(2);
                }
                case "race" -> {
                    CountDownLatch looks = new CountDownLatch(1);
                    boolean[] answered = new boolean[1];
                    Thread t = plain(() -> {
                        looks.countDown();
                        while (hasTask() && !answered[0]) {
                            Thread.onSpinWait();
                        }
                        boolean late = answered[0] || hasTask();
                        attempt(control, call);
                        inTheStep = !late && !hasTask();
                    });
                    caller = t;
                    await(looks);
                    // one step, and one execution: a second one would be a second chance to see the call
                    Channel.send(CommunicationModel.ASYN, SELF, MESSAGE);
                    answered[0] = true;
                    join(t, 10_000);
                }
                case "closed", "late" -> {
                    older.execute(() -> {
                        while (place.equals("late") ? control.verdict() == null : control.active()) {
                            Thread.onSpinWait();
                        }
                        // Once: in a loop a later call would hide that the first one was lost.
                        attempt(control, call);
                    });
                    // one execution, so one call
                    Channel.send(CommunicationModel.ASYN, SELF, MESSAGE);
                }
                default -> throw new IllegalArgumentException(place);
            }
        }

        /** Asks the scheduler: {@code JmcRuntime.currentTask()} does not say it to a thread that runs no task. */
        private static boolean hasTask() {
            try {
                Field scheduler = JmcRuntime.class.getDeclaredField("scheduler");
                scheduler.setAccessible(true);
                return ((Scheduler) scheduler.get(null)).currentTask() != null;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }

        /** One call; it counts if the verdict was not given when it had ended. */
        private static void attempt(RunControl control, Runnable call) {
            String how = "returned";
            try {
                call.run();
            } catch (Throwable t) {
                how = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            boolean before = control.verdict() == null || control.verdict().kind() == Verdict.Kind.UNKNOWN;
            if (before) {
                synchronized (CALLED) {
                    CALLED.add(how);
                }
            }
        }

        private static Thread plain(Runnable code) {
            Thread t = new Thread(code, "plain");
            t.setDaemon(true);
            t.start();
            return t;
        }

        private static void join(Thread t, long millis) {
            try {
                t.join(millis);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        private static void await(CountDownLatch latch) {
            try {
                latch.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(Long.MAX_VALUE);
        } catch (InterruptedException e) {
            // the end
        }
    }

    private static List<String> names(Map<String, Runnable> first, Map<String, Runnable> second) {
        List<String> all = new ArrayList<>(first.keySet());
        all.addAll(second.keySet());
        return all;
    }

    private static void refused(String place, List<String> names) throws Exception {
        List<String> wrong = new ArrayList<>();
        int missed = 0;
        for (String name : names) {
            String line = PlainThreadTest.run(Child.class, RESULT, place + "/" + name);
            // Runs that show nothing: the call may have missed the step.
            for (int i = 0; i < 10 && place.equals("race") && line.startsWith(NOTED)
                    && !line.endsWith(IN_STEP); i++) {
                missed++;
                line = PlainThreadTest.run(Child.class, RESULT, place + "/" + name);
            }
            // The text shows that the call itself was seen, not its event. The verdict can come before it has ended.
            if (!line.startsWith(NOTED) || place.equals("race") && !line.endsWith(IN_STEP)) {
                wrong.add(place + "/" + name + ": " + line);
            }
        }
        if (place.equals("race")) {
            System.out.println("RACE the call missed the step in " + missed + " runs, for " + names.size() + " calls");
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void insideTheRun_isRefused() throws Exception {
        refused("inside", names(SILENT, CALLS));
    }

    @Test
    void inASchedulingStep_isRefused() throws Exception {
        refused("step", names(SILENT, CALLS));
    }

    @Test
    void inASchedulingStep_withoutHelpOfTheEngine_isRefused() throws Exception {
        refused("race", new ArrayList<>(CALLS.keySet()));
    }

    /**
     * Never SAFE. CALLER if the call comes before the verdict. Otherwise REFUSED with the name of the thread: it still
     * ran when the checker looked, and the check has ended with that text. Which one comes depends on the schedule;
     * some call has to be noted, which 16 and 17 of 17 were.
     */
    @Test
    void afterTheGateHasClosed_isRefused() throws Exception {
        List<String> wrong = new ArrayList<>();
        int called = 0;
        List<String> names = names(SILENT, CALLS);
        for (String name : names) {
            String line = PlainThreadTest.run(Child.class, RESULT, "closed/" + name);
            if (line.startsWith(NOTED)) {
                called++;
            } else if (!line.startsWith(STILL_RUNS)) {
                wrong.add("closed/" + name + ": " + line);
            }
        }
        System.out.println("CLOSED CALLER " + called + " of " + names.size());
        assertEquals(List.of(), wrong);
        assertTrue(called > 0, "no call after the gate has closed was noted");
    }

    /** The second outcome of {@link #afterTheGateHasClosed_isRefused}, whatever the schedule is. */
    @Test
    void afterTheVerdict_theThreadIsRefused() throws Exception {
        for (String name : List.of("send", "self")) {
            String line = PlainThreadTest.run(Child.class, RESULT, "late/" + name);
            assertTrue(line.startsWith(STILL_RUNS), line);
        }
    }

    /** Known limit: a call that fails on a {@code null} argument before it does anything of JMC is not seen. */
    @Test
    void knownLimit_callsThatFailOnNull() throws Exception {
        for (String name : NULLS.keySet()) {
            String line = PlainThreadTest.run(Child.class, RESULT, "inside/" + name);
            assertTrue(line.startsWith(RESULT + "SAFE; ") && line.contains("[NullPointerException: "), line);
        }
    }

    /**
     * Known limit: methods of the runtime itself raise no event, and (B) excludes them. The run is SAFE if the call
     * changed nothing that the run sees: the state of a running process is set again at its next request, and a process
     * that waits cannot be paused again. A join in a scheduling step asks for a further step. If the process has made
     * its next request before that step, the run does not see it either. JMC refuses a new task and a yield of a thread
     * that it does not control.
     */
    @Test
    void knownLimit_rawMethods() throws Exception {
        List<String> safe = List.of("inside/rawTerminate", "step/rawPause", "step/rawYieldOfTask");
        List<String> either = List.of("step/rawJoin");
        for (String place : List.of("inside", "step")) {
            for (String name : RAW.keySet()) {
                String c = place + "/" + name;
                String line = PlainThreadTest.run(Child.class, RESULT, c);
                boolean isSafe = line.startsWith(RESULT + "SAFE; ");
                assertTrue(isSafe || line.startsWith(RESULT + "UNKNOWN "), c + ": " + line);
                assertTrue(either.contains(c) || isSafe == safe.contains(c), c + ": " + line);
            }
        }
    }
}
