package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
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

    /** The control: without an assumption that fails, the write is seen. */
    @Test
    void withoutAFailedAssumption() throws Exception {
        assertEquals(Set.of(0, 1), read(() -> JmcAssume.assume(true), s -> s.field = 1, s -> s.field));
    }
}
