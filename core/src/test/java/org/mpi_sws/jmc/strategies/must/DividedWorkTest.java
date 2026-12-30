package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/**
 * A process that does a part of a parallel stream, or of other work of the common pool, and reads and writes a field in
 * it. JMC refuses that and keeps the events from the strategy: the run is inconclusive, whatever follows. Without
 * a Java agent the program gives the events itself, as instrumented code does. Each case runs in a JVM of its own.
 */
class DividedWorkTest {

    private static final String RESULT = "DIVIDED ";
    private static final String TOLD =
            "UNKNOWN REFUSED not supported: code of the program in a parallel stream or another ForkJoinTask";
    /** A thread of the pool is refused first; which one is first depends on the schedule. */
    private static final String POOL_FIRST = "UNKNOWN REFUSED not supported: code of the program on a thread that JMC"
            + " does not control \\(java\\.util\\.concurrent\\.ForkJoinWorkerThread"
            + " \"ForkJoinPool\\.commonPool-worker-\\d+\"\\)";
    private static final List<String> ENDS = List.of("ok", "fails", "otherFails");

    private static String run(String name) throws Exception {
        String line = PlainThreadTest.run(Child.class, RESULT, name);
        assertTrue(line.startsWith(RESULT), line);
        return line.substring(RESULT.length());
    }

    /**
     * The process gets no exception here: it helps the pool, and goes on without its event. In {@code ok} no assertion
     * fails, in {@code fails} one of the same process, in {@code otherFails} one of another process.
     */
    @Test
    void taskOfTheCommonPool_isToldToTheRun() throws Exception {
        for (String event : List.of("raw", "utils")) {
            for (String end : ENDS) {
                for (String pool : List.of("used", "new")) {
                    String name = "invoke/" + event + "/process/thrown/" + end + "/" + pool;
                    assertEquals(TOLD, run(name), name);
                }
            }
        }
    }

    /** Only the process gives events. It gets JMC's exception in its first part, and in {@code caught} catches it. */
    @Test
    void parallelStreamOfTheProcess_isToldToTheRun() throws Exception {
        for (String work : List.of("stream", "long")) {
            for (String then : List.of("thrown", "caught")) {
                for (String end : ENDS) {
                    String name = work + "/raw/process/" + then + "/" + end + "/used";
                    assertEquals(TOLD, run(name), name);
                }
            }
        }
    }

    /** Every part gives events, also those that threads of the pool do. */
    @Test
    void eventsOfAllThreads_areToldToTheRun() throws Exception {
        for (String work : List.of("invoke", "stream", "long")) {
            for (String event : List.of("raw", "utils")) {
                for (String end : ENDS) {
                    String name = work + "/" + event + "/all/caught/" + end + "/used";
                    String line = run(name);
                    assertTrue(line.equals(TOLD) || line.matches(POOL_FIRST), name + ": " + line);
                }
            }
        }
    }

    /**
     * The assertion holds in Java: every part is done. With JMC's exception, which the program catches, parts are
     * missing, and the assertion fails. The control gives no event and so gets no exception.
     */
    @Test
    void assertionThatHoldsInJava_isNoFailure() throws Exception {
        assertEquals("SAFE", run("stream/none/process/caught/complete/used"));
        for (int i = 0; i < 5; i++) {
            assertEquals(TOLD, run("stream/raw/process/caught/complete/used"));
        }
    }

    /**
     * JMC has refused a thread of the pool before, in an operation that is no event. That is the reason, and it was
     * told: then the process helps the pool ({@code invoke}), or does the first part of a stream.
     */
    @Test
    void processAfterARefusalOfThePool_isToldToTheRun() throws Exception {
        for (String work : List.of("invoke", "stream")) {
            for (String end : ENDS) {
                String name = work + "/raw/process/caught/" + end + "/refused";
                String line = run(name);
                assertTrue(line.matches(POOL_FIRST), name + ": " + line);
            }
        }
    }

    /** The control: without an event nothing is refused, and a failure is reported. */
    @Test
    void workWithoutEvents_isAllowed() throws Exception {
        for (String work : List.of("invoke", "stream")) {
            assertEquals("SAFE", run(work + "/none/all/thrown/ok/used"));
            assertEquals("UNSAFE", run(work + "/none/all/thrown/fails/used"));
        }
    }

    /** {@code work/event/who/then/end/pool}, as above. */
    static final class Child {

        private static final String OWNER = "org/mpi_sws/jmc/strategies/must/DividedWorkTest$Child";
        private int field;

        public static void main(String[] args) {
            String out;
            try {
                Verdict v = CutoffRun.run(new Child().program(args[0].split("/")), CutoffRun.Options.defaults()
                        .withReportPath("build/test-results/cutoff-divided-work")).verdict();
                out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail());
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }

        private Runnable program(String[] c) {
            if (!c[5].equals("new")) {
                // So that the pool's threads live before the run: it refuses those that begin in it.
                IntStream.range(0, 2_000).parallel().forEach(i -> rest());
            }
            int parts = c[0].equals("long") ? 2_000 : 64;
            Runnable body = () -> {
                Thread process = Thread.currentThread();
                Nondet.chooseIndex(2);
                if (c[5].equals("refused")) {
                    refuseAThreadOfThePool();
                }
                AtomicInteger done = new AtomicInteger();
                Runnable part = () -> {
                    if (c[2].equals("all") || Thread.currentThread() == process) {
                        access(c[1]);
                    }
                    done.incrementAndGet();
                };
                try {
                    if (c[0].equals("invoke")) {
                        // A thread of the pool can take the task first. Again then, until the process has done one.
                        boolean[] byTheProcess = new boolean[1];
                        for (int i = 0; i < 10_000 && !byTheProcess[0]; i++) {
                            ForkJoinPool.commonPool().invoke(new RecursiveAction() {
                                private static final long serialVersionUID = 1;

                                @Override
                                protected void compute() {
                                    byTheProcess[0] |= Thread.currentThread() == process;
                                    part.run();
                                }
                            });
                        }
                        if (!byTheProcess[0]) {
                            throw new IllegalStateException("the process has done no task");
                        }
                    } else {
                        IntStream.range(0, parts).parallel().forEach(i -> {
                            rest();
                            part.run();
                        });
                    }
                } catch (RuntimeException e) {
                    if (!c[3].equals("caught")) {
                        throw e;
                    }
                }
                JmcAssert.check(!c[4].equals("fails") && (!c[4].equals("complete") || done.get() == parts));
            };
            return () -> {
                MpProcess.Pending p = MpProcess.create("p");
                MpProcess.Pending q = c[4].equals("otherFails") ? MpProcess.create("q") : null;
                p.start(body);
                if (q != null) {
                    q.start(() -> {
                        Nondet.chooseIndex(2);
                        JmcAssert.check(false);
                    });
                }
            };
        }

        /** JMC asks this for a lock or a static field. */
        private static void refuseAThreadOfThePool() {
            CountDownLatch asked = new CountDownLatch(1);
            AtomicInteger refused = new AtomicInteger();
            ForkJoinPool.commonPool().execute(() -> {
                refused.set(JmcRuntime.refusesCaller() ? 1 : 0);
                asked.countDown();
            });
            try {
                asked.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            if (refused.get() != 1) {
                throw new IllegalStateException("the thread of the pool was not refused");
            }
        }

        private void access(String event) {
            if (event.equals("raw")) {
                for (JmcRuntimeEvent.Type t : List.of(JmcRuntimeEvent.Type.READ_EVENT,
                        JmcRuntimeEvent.Type.WRITE_EVENT)) {
                    JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(t).taskId(2L).param("owner", OWNER)
                            .param("name", "field").param("descriptor", "I").param("instance", this)
                            .param("newValue", 1).build());
                }
            } else if (event.equals("utils")) {
                JmcRuntimeUtils.readEventWithoutYield(this, OWNER, "field", "I");
                JmcRuntimeUtils.writeEventWithoutYield(this, 1, OWNER, "field", "I");
            }
            field++;
        }

        private static void rest() {
            try {
                Thread.sleep(0, 200_000);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
