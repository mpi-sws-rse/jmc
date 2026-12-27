package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/** The first concrete values of symbolic variables follow the seed of the check. */
@JmcIgnoreInstrumentation
public class SymbolicSeedTest {

    /** What the program reports in each execution of a check, in the order of the executions. */
    private static List<String> check(long seed) throws Exception {
        List<String> ends = new ArrayList<>();
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .solver("z3")
                        .seed(seed)
                        .numIterations(100)
                        .reportPath(Files.createTempDirectory("jmc-symbolic-seed").toString())
                        .debug(false)
                        .build();
        new JmcModelChecker(config)
                .check(
                        new JmcFunctionalTestTarget(
                                "seed", () -> SymbolicSeedProgram.execute(ends::add)));
        return ends;
    }

    @Test
    public void theSameSeedGivesTheSameCheck() throws Exception {
        for (long seed = 1; seed <= 20; seed++) {
            List<String> first = check(seed);
            // Two results for each condition; b reads the value of a or the first one.
            assertEquals(8, first.size());
            for (int i = 0; i < 3; i++) {
                assertEquals(first, check(seed));
            }
        }
    }

    @Test
    public void eachResultComesFirstForSomeSeed() throws Exception {
        Set<String> first = new HashSet<>();
        for (long seed = 1; seed <= 8; seed++) {
            // The first word is 1 if u is positive, and 2 if not.
            first.add(check(seed).get(0).split(" ")[0]);
        }
        assertEquals(Set.of("1", "2"), first);
    }
}
