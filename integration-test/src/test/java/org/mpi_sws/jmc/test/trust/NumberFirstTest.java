package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/** A comparison with the number on the left means what it says: {@code gt(5, u)} is 5 &gt; u. */
@JmcIgnoreInstrumentation
public class NumberFirstTest {

    @ParameterizedTest(name = "5 {0} u")
    @CsvSource({
        ">=, true, true, false",
        ">, true, false, false",
        "<=, false, true, true",
        "<, false, false, true",
        "==, false, true, false",
        "!=, true, false, true"
    })
    void comparison(String operator, boolean below, boolean at, boolean above) throws Exception {
        List<String> ends = new ArrayList<>();
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .solver("z3")
                        .numIterations(100)
                        .reportPath(Files.createTempDirectory("jmc-number-first").toString())
                        .debug(false)
                        .build();
        new JmcModelChecker(config)
                .check(
                        new JmcFunctionalTestTarget(
                                "comparison",
                                () -> NumberFirstProgram.execute(operator, ends::add)));
        assertEquals(
                List.of("above " + above, "at " + at, "below " + below),
                ends.stream().sorted().toList());
    }
}
