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

/**
 * Trust and a field that is accessed through a class and its subclass: an inherited field is one
 * location, a static field and a static field that hides it are two.
 */
@JmcIgnoreInstrumentation
public class InheritedFieldTest {

    @ParameterizedTest
    @CsvSource({
        "INHERITED_STATIC, FIFO, 0 1", "INHERITED_STATIC, LIFO, 0 1",
        "INHERITED_STATIC_WRITTEN_BELOW, FIFO, 0 1", "INHERITED_STATIC_WRITTEN_BELOW, LIFO, 0 1",
        "SAME_NAME, FIFO, 0 1", "SAME_NAME, LIFO, 0 1",
        "HIDDEN_STATIC, FIFO, 0", "HIDDEN_STATIC, LIFO, 0",
        "INHERITED_INSTANCE, FIFO, 0 1", "INHERITED_INSTANCE, LIFO, 0 1"
    })
    void eachPossibleValueIsReadOnce(
            String access, TrustStrategy.SchedulingPolicy policy, String values) throws Exception {
        List<Integer> seen = new ArrayList<>();
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(policy)
                        .seed(1L)
                        .numIterations(100)
                        .reportPath(Files.createTempDirectory("jmc-inherited").toString())
                        .debug(false)
                        .build();
        new JmcModelChecker(config)
                .check(
                        new JmcFunctionalTestTarget(
                                "inherited",
                                () -> InheritedFieldProgram.execute(access, seen::add)));
        assertEquals(
                List.of(values.split(" ")), seen.stream().sorted().map(String::valueOf).toList());
    }
}
