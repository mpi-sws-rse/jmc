package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.io.IOException;
import java.lang.ref.Cleaner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/**
 * Plain threads ({@code java.lang.Thread}) of a program in a cutoff run ({@link PlainThreads}): the run is refused if
 * one lives at the end of an iteration or of the run, or calls JMC before the last look. Each case runs in a JVM of its
 * own.
 */
class PlainThreadTest {

    private static final String RESULT = "PLAIN ";
    /** The run itself has found the thread. */
    private static final String FOUND = "UNKNOWN REFUSED a plain thread of the program: plain";
    /** How often a case that depends on the schedule runs. */
    private static final int RUNS = Integer.getInteger("jmc.test.plainThreadRuns", 5);

    private static String run(String name) throws Exception {
        return run(Child.class, RESULT, name);
    }

    /** Runs the main class in a JVM of its own, and gives its line that begins with {@code result}. */
    static String run(Class<?> main, String result, String name) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), main.getName(), name)
                .redirectErrorStream(true).start();
        try {
            p.getOutputStream().close();
            CompletableFuture<byte[]> read = new CompletableFuture<>();
            Thread reader = new Thread(() -> {
                try {
                    read.complete(p.getInputStream().readAllBytes());
                } catch (IOException e) {
                    read.completeExceptionally(e);
                }
            }, "child-output");
            reader.setDaemon(true);
            reader.start();
            assertTrue(p.waitFor(60, TimeUnit.SECONDS), name + ": the child does not end");
            String out = new String(read.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            String line = out.lines().filter(l -> l.startsWith(result)).findFirst().orElse("no result\n" + out);
            System.out.println(name + ": " + line);
            return line;
        } finally {
            p.destroyForcibly();
        }
    }

    private static void expect(String name, String result) throws Exception {
        assertEquals(RESULT + result, run(name), name);
    }

    static final class Child {

        /** What a thread found after the verdict; {@code null} for none. */
        private static volatile CompletableFuture<String> afterwards;

        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Options options =
                        CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-plain-threads");
                if (args[0].equals("declarationCheck")) {
                    DeclarationCheck c = CutoffRun.checkDeclarations(silent(), options, 2);
                    out = c.outcome() + " " + c.stop().reason() + " " + c.stop().detail();
                } else {
                    Verdict v = switch (args[0]) {
                        case "engineThread" -> engineThread(options, true);
                        case "engineThreadNotNamed" -> engineThread(options, false);
                        case "tearDown/ND_EVENT", "tearDown/START_EVENT", "tearDown/WRITE_EVENT",
                                "lastLook/ND_EVENT", "lastLook/START_EVENT", "lastLook/WRITE_EVENT" ->
                                lateEvent(options, args[0].startsWith("tearDown"),
                                        args[0].substring(args[0].indexOf('/') + 1));
                        default -> CutoffRun.run(program(args[0]), options).verdict();
                    };
                    verdictGiven.countDown();
                    out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail())
                            + (afterwards == null ? "" : ", then " + afterwards.get(10, TimeUnit.SECONDS));
                }
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        private static final CountDownLatch verdictGiven = new CountDownLatch(1);

        /** The engine of the cutoff mode, with a thread of its own, as a solver has one. */
        private static Verdict engineThread(CutoffRun.Options options, boolean named) {
            return CutoffRun.run(oneChoice(() -> { }), options, control -> new MustStrategy(control) {
                private boolean made;

                @Override
                public void initIteration(int number, JmcModelCheckerReport report) throws HaltCheckerException {
                    if (!made) {
                        made = true;
                        Thread t = new Thread(PlainThreadTest::sleepForEver, "engine");
                        t.setDaemon(true);
                        if (named) {
                            control.threadOfTheTool(t);
                        }
                        t.start();
                    }
                    super.initIteration(number, report);
                }
            }).verdict();
        }

        /**
         * A thread that lived before the run gives one event: while the engine is torn down, or when the checker has
         * ended and only the last look of the run is left. The run goes on only when the thread has ended.
         */
        private static Verdict lateEvent(CutoffRun.Options options, boolean atTheTearDown, String type) {
            CountDownLatch asked = new CountDownLatch(1);
            CompletableFuture<String> answer = new CompletableFuture<>();
            Thread old = start(() -> {
                try {
                    asked.await();
                } catch (InterruptedException e) {
                    return;
                }
                answer.complete(event(JmcRuntimeEvent.Type.valueOf(type)));
            });
            Runnable giveTheEvent = () -> {
                asked.countDown();
                try {
                    old.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                // Only now: the result of the child names the event only if it came before the verdict.
                afterwards = answer;
            };
            if (!atTheTearDown) {
                CutoffRun.beforeTheLastLook = () -> {
                    if (JmcRefusal.inACheck()) {
                        throw new IllegalStateException("the checker still records refusals");
                    }
                    giveTheEvent.run();
                };
            }
            return CutoffRun.run(oneChoice(() -> { }), options, control -> new MustStrategy(control) {
                @Override
                public void teardown(JmcModelCheckerReport report) {
                    if (atTheTearDown) {
                        giveTheEvent.run();
                    }
                    super.teardown(report);
                }
            }).verdict();
        }

        private static Runnable program(String name) {
            // These two threads live before the run.
            ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "pool");
                t.setDaemon(true);
                return t;
            });
            for (int i = 0; i < 2; i++) {
                pool.execute(() -> { });
            }
            return switch (name) {
                case "ordinary" -> oneChoice(() -> { });
                case "cleaner" -> oneChoice(Cleaner::create);
                case "silent" -> silent();
                case "silentOfTheInitialiser" -> () -> {
                    start(PlainThreadTest::sleepForEver);
                    oneChoice(() -> { }).run();
                };
                case "parallelStream" -> oneChoice(() -> IntStream.range(0, 1_000).parallel().forEach(i -> {
                    try {
                        Thread.sleep(0, 1_000);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }));
                case "endsEarly" -> oneChoice(() -> {
                    try {
                        start(() -> { }).join();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
                case "call/1", "event/1", "call/2", "event/2" -> {
                    // No choice: the thread calls after the last iteration.
                    int moves = name.charAt(name.length() - 1) - '0';
                    yield () -> MpProcess.create("p").start(() -> {
                        long from = Generation.current();
                        start(() -> {
                            spinUntil(() -> Generation.current() >= from + moves);
                            attempt(name.startsWith("call"));
                        });
                    });
                }
                case "event/closed" -> () -> MpProcess.create("p").start(() -> start(() -> {
                    RunControl control = (RunControl) JmcRuntime.strategy();
                    spinUntil(() -> !control.active());
                    attempt(false);
                }));
                case "poolCallsInTheRun" -> oneChoice(() -> {
                    try {
                        pool.submit(() -> attempt(false)).get();
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
                case "poolCallsAfterTheVerdict" -> {
                    afterwards = new CompletableFuture<>();
                    pool.execute(() -> {
                        try {
                            verdictGiven.await();
                        } catch (InterruptedException e) {
                            return;
                        }
                        afterwards.complete(attempt(false));
                    });
                    yield oneChoice(() -> { });
                }
                default -> throw new IllegalArgumentException(name);
            };
        }

        private static Runnable silent() {
            return oneChoice(() -> start(PlainThreadTest::sleepForEver));
        }

        private static Runnable oneChoice(Runnable before) {
            return () -> MpProcess.create("p").start(() -> {
                before.run();
                Nondet.chooseIndex(2);
            });
        }
    }

    private static Thread start(Runnable code) {
        Thread t = new Thread(code, "plain");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void sleepForEver() {
        try {
            Thread.sleep(Long.MAX_VALUE);
        } catch (InterruptedException e) {
            // the end
        }
    }

    private static void spinUntil(BooleanSupplier condition) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    /** A call of the API, or an event given to the runtime directly; the text of what it threw. */
    private static String attempt(boolean api) {
        try {
            if (api) {
                Nondet.chooseIndex(2);
            } else {
                JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.ND_EVENT).taskId(2L)
                        .param("optionCount", 2).build());
            }
            return "returned";
        } catch (Throwable t) {
            return t.getMessage();
        }
    }

    /** Gives an event to the runtime directly; the text of what it threw. */
    private static String event(JmcRuntimeEvent.Type type) {
        try {
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(type).taskId(2L).param("optionCount", 2)
                    .param("startedBy", 1L).build());
            return "returned";
        } catch (Throwable t) {
            return t.getMessage();
        }
    }

    /** Threads that lived before the run, those of the JVM, and one that the engine names. */
    @Test
    void otherThreads_areNotRefused() throws Exception {
        expect("ordinary", "SAFE");
        expect("cleaner", "SAFE");
        expect("engineThread", "SAFE");
    }

    /** The control of the case above: without the name the engine's thread is found. */
    @Test
    void threadOfTheEngine_mustBeNamed() throws Exception {
        expect("engineThreadNotNamed", "UNKNOWN REFUSED a plain thread of the program: engine");
    }

    @Test
    void silentThread_isRefused() throws Exception {
        expect("silent", "UNKNOWN REFUSED a plain thread of the program: plain");
        expect("silentOfTheInitialiser", "UNKNOWN REFUSED a plain thread of the program: plain");
        expect("declarationCheck", "INCOMPLETE REFUSED a plain thread of the program: plain");
    }

    @Test
    void parallelStream_isRefused() throws Exception {
        String line = run("parallelStream");
        assertTrue(line.startsWith(RESULT + "UNKNOWN REFUSED a plain thread of the program: ForkJoinPool"), line);
    }

    /**
     * The thread calls JMC when the last iteration has just ended. After the reset, at the start of the next iteration
     * or of the attempt to begin one, the run looks for threads of the program too. Which of the two is first depends
     * on the schedule, so each case has two texts; the verdict does not depend on it.
     */
    @Test
    void callAfterTheLastIteration_isNeverSafe() throws Exception {
        for (int i = 0; i < RUNS; i++) {
            // An operation of the API tells the run itself, before it does anything else.
            eitherOf("call/1", "UNKNOWN CALLER a call of JMC by a thread that is no process", FOUND);
            // JMC refuses an event before the run gets it, and tells the run: the reason is never CALLER.
            eitherOf("event/1", "UNKNOWN " + refusedByJmc("plain"), FOUND);
        }
    }

    /**
     * The thread calls only after the tear-down began, or when the gate has closed. It lived before that, when the run
     * tried to begin the next iteration and looked for threads: that has found it and is always the reason.
     */
    @Test
    void callAfterTheTearDownBegan_isNeverSafe() throws Exception {
        for (int i = 0; i < RUNS; i++) {
            for (String name : new String[] {"call/2", "event/2", "event/closed"}) {
                expect(name, FOUND);
            }
        }
    }

    private static void eitherOf(String name, String called, String found) throws Exception {
        String line = run(name);
        assertTrue(line.equals(RESULT + called) || line.equals(RESULT + found), name + ": " + line);
    }

    /** A call in the run by a thread that lived before it. JMC refuses the event itself, and tells the run. */
    @Test
    void callByAnOlderThread_isRefused() throws Exception {
        expect("poolCallsInTheRun", "UNKNOWN " + refusedByJmc("pool"));
    }

    /**
     * An event of a thread that lived before the run, after the last iteration and before the verdict. JMC's runtime
     * refuses it or drops it, so the engine sees none; the run must be told all the same.
     */
    @Test
    void eventOfAnOlderThreadAtTheTearDown_isNeverSafe() throws Exception {
        for (String type : new String[] {"ND_EVENT", "START_EVENT", "WRITE_EVENT"}) {
            expect("tearDown/" + type, "UNKNOWN " + refusedByJmc("plain") + ", then " + afterTheEvent(type));
        }
    }

    /**
     * The same after the checker has ended, when SAFE is latched and only the last look is left. JMC records no
     * refusal any more, so only the run can tell.
     */
    @Test
    void eventOfAnOlderThreadBeforeTheLastLook_isNeverSafe() throws Exception {
        for (String type : new String[] {"ND_EVENT", "START_EVENT", "WRITE_EVENT"}) {
            expect("lastLook/" + type, "UNKNOWN CALLER a call of JMC by a thread that is no process, then "
                    + afterTheEvent(type));
        }
    }

    /** The reason and the text if JMC refuses the thread before the end of the check. */
    private static String refusedByJmc(String thread) {
        return "REFUSED not supported: code of the program on a thread that JMC does not control (java.lang.Thread \""
                + thread + "\")";
    }

    /** JMC drops an event of shared memory there, and refuses the others. */
    private static String afterTheEvent(String type) {
        return type.equals("WRITE_EVENT") ? "returned"
                : "not supported outside a check: the operation of a " + type + " in instrumented code";
    }

    /** Known limit: a thread that starts and ends within an iteration and does not call JMC is not seen. */
    @Test
    void knownLimit_threadThatEndsEarly_isNotSeen() throws Exception {
        expect("endsEarly", "SAFE");
    }

    /**
     * Known limit: the verdict is given; the call fails and changes nothing. The thread lived before the run. JMC
     * refuses the call as code outside a check.
     */
    @Test
    void knownLimit_callAfterTheVerdict() throws Exception {
        expect("poolCallsAfterTheVerdict", "SAFE, then not supported outside a check: the operation of a ND_EVENT"
                + " in instrumented code");
    }
}
