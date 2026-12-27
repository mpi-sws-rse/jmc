package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Symbolic integers are Java integers: a check explores exactly the results that conditions can
 * have for values of type {@code int}, with overflow and with the division of Java.
 */
@JmcIgnoreInstrumentation
public class SymbolicIntTest {

    /** The results that the conditions have for many integers, all of the interesting ones. */
    private static Set<String> possible(String conditions) {
        List<Integer> values = new ArrayList<>();
        for (int i = -100; i <= 100; i++) {
            values.add(i);
            values.add(Integer.MIN_VALUE + 100 + i);
            values.add(Integer.MAX_VALUE - 100 + i);
        }
        Random random = new Random(1);
        for (int i = 0; i < 1000; i++) {
            values.add(random.nextInt());
        }
        Set<String> results = new TreeSet<>();
        for (int u : values) {
            for (int v : values) {
                results.add(SymbolicIntProgram.inJava(conditions, u, v));
            }
        }
        return results;
    }

    /**
     * The numbers of results are counted by hand. For {@code factor}, the product can have any sign
     * whatever the sign of u, and is below 70000 if it is at most 5. For {@code quotient and
     * remainder}, u is positive if the quotient is above 3 or the remainder is 2. For {@code
     * limits}, u equals its opposite only if it is zero or the smallest integer.
     */
    @ParameterizedTest
    @CsvSource({
        "factor, 1, 6", "factor, 2, 6",
        "quotient and remainder, 1, 5", "quotient and remainder, 2, 5",
        "successor, 1, 3", "successor, 2, 3",
        "opposite, 1, 3", "opposite, 2, 3",
        "negative divisor, 1, 5", "limits, 1, 4",
        "two variables, 1, 5"
    })
    void eachPossibleResultOnce(String conditions, int threads, int results) throws Exception {
        Set<String> possible = possible(conditions);
        assertEquals(results, possible.size(), "results in Java: " + possible);
        List<String> expected = new ArrayList<>();
        for (String first : possible) {
            if (threads == 1) {
                expected.add(first);
            } else {
                possible.forEach(second -> expected.add(first + " " + second));
            }
        }
        for (long seed = 1; seed <= 3; seed++) {
            List<String> ends = new ArrayList<>();
            JmcCheckerConfiguration config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType("trust")
                            .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                            .solver("z3")
                            .seed(seed)
                            .numIterations(1000)
                            .reportPath(Files.createTempDirectory("jmc-symbolic-int").toString())
                            .debug(false)
                            .build();
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    "integers",
                                    () ->
                                            SymbolicIntProgram.execute(
                                                    conditions, threads, ends::add)));
            assertEquals(expected, ends.stream().sorted().toList(), "seed " + seed);
        }
    }
}
