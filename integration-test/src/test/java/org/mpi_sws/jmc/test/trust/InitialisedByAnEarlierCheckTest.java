package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * The initialisers of the classes that an earlier check in the JVM has used run at the start of
 * every execution, the first one included: trust repeats it, and needs the same steps for that.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InitialisedByAnEarlierCheckTest {

    private static JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder configuration, String use, List<Integer> results)
            throws Exception {
        return new JmcModelChecker(configuration.seed(1L).build())
                .check(
                        new JmcFunctionalTestTarget(
                                "initialiser",
                                () -> results.add(InitialisedByAnEarlierCheckProgram.run(use))));
    }

    @ParameterizedTest
    @CsvSource({"FIFO, FIFO", "LIFO, LIFO", "RANDOM, RANDOM", "FIFO, a lock"})
    public void bothOrdersOfTheLock(SchedulingPolicy policy, String use) throws Exception {
        List<Integer> results = new ArrayList<>();
        check(
                new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(1),
                use,
                results);
        assertEquals(List.of(2), results);

        results.clear();
        JmcModelCheckerReport report =
                check(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(20),
                        use,
                        results);
        assertEquals(2, report.getTotalIterations());
        assertEquals(0, report.getBlockedIterations());
        assertEquals(List.of(2, 2), results);
    }
}
