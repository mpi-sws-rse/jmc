package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * The clean-up of a stopped process is the first code in the JVM that uses a class. Its static initializer has to run to
 * its end, or the class would be lost for the program.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CleanUpUsesAClassFirstTest {

    static class Box {
        int value;

        Box(int value) {
            this.value = value;
        }
    }

    // One for each strategy, since a class is initialized once in a JVM.
    static class OfMust {
        static int n = 0;
        static Box box = new Box(n + 1);
    }

    static class OfMpRandom {
        static int n = 0;
        static Box box = new Box(n + 1);
    }

    private record Use(Runnable write, Runnable read) {}

    // Not static: with managed statics a static field of an instrumented class cannot be used outside a check.
    private final Map<String, Use> uses =
            Map.of(
                    "must", new Use(() -> OfMust.n++, () -> expect(OfMust.box.value)),
                    "mp-random", new Use(() -> OfMpRandom.n++, () -> expect(OfMpRandom.box.value)));

    private static void expect(int value) {
        if (value != 1) {
            throw new AssertionError("box holds " + value);
        }
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(5)
                                .seed(1L)
                                .reportPath("build/test-results/clean-up-uses-a-class-first")
                                .build())
                .check(new JmcFunctionalTestTarget("first", program::run));
    }

    private static void stopThenWrite(Runnable stop, Runnable write) {
        try {
            stop.run();
        } finally {
            write.run();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-random"})
    @RefusedAtFirstUse
    void ofAProcess(String strategy) throws Exception {
        Use use = uses.get(strategy);
        check(
                strategy,
                () -> {
                    MpProcess.runMain(
                            () -> {
                                MpProcess.spawnDaemon(() -> stopThenWrite(() -> MpProcess.assume(false), use.write));
                                MpProcess.spawn(() -> { }).await();
                            });
                    use.read.run();
                });
        JmcModelCheckerReport next =
                check(strategy, () -> MpProcess.runMain(() -> MpProcess.spawn(use.read).await()));
        assertTrue(next.getTotalIterations() > 0);
    }
}
