package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

/**
 * Shared memory that a process writes in a {@code finally} block after its assumption has failed, under {@code must}.
 * The process waits there for ever, and the block is no part of the execution. The same holds after {@link
 * JmcAssume#assume}.
 */
public class HaltedProcessMemoryTest {

    /** What two processes and main share. */
    static final class Shared {
        int field = 0;
        int[] array = new int[2];
        AtomicInteger atomic = new AtomicInteger();
    }

    /** All values that process b, and main after b, read while process a writes in its {@code finally} block. */
    private static Set<Integer> read(Runnable assumption, Consumer<Shared> write, ToIntFunction<Shared> read)
            throws Exception {
        assertEquals("true", System.getProperty("jmc.agent.readValues"), "this class needs the agent's readValues");
        String reportPath = "build/test-results/jmc-report-halted-memory";
        MustStrategy s = MustStrategy.create(1L, reportPath);
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        Runnable program =
                () -> {
                    Shared shared = new Shared();
                    MpProcess.Handle a = MpProcess.spawn(
                            "a",
                            () -> {
                                try {
                                    assumption.run();
                                } finally {
                                    write.accept(shared);
                                }
                            });
                    MpProcess.Handle b = MpProcess.spawn("b", () -> seen.add(read.applyAsInt(shared)));
                    b.await();
                    seen.add(read.applyAsInt(shared));
                    // Waits for ever if a does.
                    a.await();
                };
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("must")
                                .strategyConstructor(c -> s)
                                .numIterations(0)
                                .timeout(Duration.ofSeconds(60))
                                .seed(1L)
                                .reportPath(reportPath)
                                .build())
                .check(new JmcFunctionalTestTarget("halted-memory", () -> MpProcess.runMain(program)));
        assertTrue(s.exhausted());
        return new TreeSet<>(seen);
    }

    /** No process sees the write, whichever assumption has failed. */
    private static void notSeen(Consumer<Shared> write, ToIntFunction<Shared> read) throws Exception {
        assertEquals(Set.of(0), read(() -> MpProcess.assume(false), write, read));
        assertEquals(Set.of(0), read(() -> JmcAssume.assume(false), write, read));
    }

    @Test
    void aField() throws Exception {
        notSeen(s -> s.field = 1, s -> s.field);
    }

    @Test
    void anElement() throws Exception {
        notSeen(s -> s.array[1] = 1, s -> s.array[1]);
    }

    @Test
    void anAtomicThatIsSet() throws Exception {
        notSeen(s -> s.atomic.set(1), s -> s.atomic.get());
    }

    @Test
    void anAtomicThatIsUpdated() throws Exception {
        notSeen(s -> s.atomic.incrementAndGet(), s -> s.atomic.get());
    }

    static final class Statics {
        static int first;
        static int second;
        static int third;
    }

    /** Runs a daemon that waits for ever and writes in its {@code finally} block. */
    private static MustStrategy afterRunMain(Runnable write, Runnable other, Runnable after) throws Exception {
        String reportPath = "build/test-results/jmc-report-halted-memory";
        MustStrategy s = MustStrategy.create(1L, reportPath);
        Runnable program =
                () -> {
                    MpProcess.spawnDaemon(
                            () -> {
                                try {
                                    MpProcess.assume(false);
                                } finally {
                                    write.run();
                                }
                            });
                    MpProcess.spawn("b", other).await();
                };
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("must")
                                .strategyConstructor(c -> s)
                                .numIterations(0)
                                .timeout(Duration.ofSeconds(60))
                                .seed(1L)
                                .reportPath(reportPath)
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "halted-memory",
                                () -> {
                                    MpProcess.runMain(program);
                                    after.run();
                                }));
        return s;
    }

    /**
     * The write to a static field is in memory before the strategy is told of it, so a use by another process is
     * refused.
     */
    private static void refused(String text, Runnable write, Runnable other, Runnable after) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> afterRunMain(write, other, after));
        assertTrue(e.getMessage().contains("ownership") && e.getMessage().contains(text), e.getMessage());
    }

    /** Main reads after the last process has ended, when the daemon has been stopped. */
    @Test
    void aStaticFieldThatMainReadsAfterRunMain() {
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        refused(
                "process main read static field",
                () -> Statics.first = 1,
                () -> { },
                () -> seen.add(Statics.first));
    }

    /** No initializer sets the field again before the next execution. */
    @Test
    void aStaticFieldInTheNextExecution() {
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        refused(
                "wrote static field",
                () -> Statics.second = 1,
                () -> {
                    seen.add(Statics.second);
                    Nondet.chooseBoolean();
                },
                () -> { });
        assertEquals(Set.of(0), new TreeSet<>(seen));
    }

    /** Nobody else uses the field, so nobody sees the write. */
    @Test
    void aStaticFieldOfTheStoppedProcessOnly() throws Exception {
        assertTrue(afterRunMain(() -> Statics.third = 1, Nondet::chooseBoolean, () -> { }).exhausted());
    }

    /** The control: without an assumption that fails, the write is seen. */
    @Test
    void withoutAFailedAssumption() throws Exception {
        assertEquals(Set.of(0, 1), read(() -> JmcAssume.assume(true), s -> s.field = 1, s -> s.field));
    }
}
