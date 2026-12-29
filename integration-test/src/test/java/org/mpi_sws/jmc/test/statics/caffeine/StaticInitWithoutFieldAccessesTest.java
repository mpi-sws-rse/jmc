package org.mpi_sws.jmc.test.statics.caffeine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Static initialisers that run inside each other, with an agent that does not instrument field
 * accesses. The runtime then runs the outer initialiser again before the nested one, and the nested
 * one reads what the outer one has assigned.
 *
 * <p>The Gradle task {@code testSyncPointsOnly} has such an agent. It runs the tests of the
 * packages named {@code caffeine}, which is why this class is in one. With another agent it is
 * skipped.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class StaticInitWithoutFieldAccessesTest {

    /** The values of the agent option that leave field accesses out, in lower case. */
    private static final Set<String> WITHOUT_FIELD_ACCESSES =
            Set.of("sync_points_only", "syncpointsonly", "sync");

    /**
     * Whether the agent of this JVM leaves field accesses as they are. Reads the option as the
     * agent does: without regard to case, and with a hyphen for an underscore.
     */
    private static boolean fieldAccessesAreLeftOut() {
        String option = "instrumentationLevel=";
        return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(argument -> argument.startsWith("-javaagent:"))
                .map(argument -> argument.substring(argument.indexOf('=') + 1))
                .flatMap(options -> Arrays.stream(options.split(",")))
                .filter(token -> token.startsWith(option))
                .map(token -> token.substring(option.length()).toLowerCase().replace('-', '_'))
                .anyMatch(WITHOUT_FIELD_ACCESSES::contains);
    }

    /**
     * The outer initialiser assigns 10 and then makes the JVM run the nested one, which adds 1.
     * Each execution of two checks finds 10 and 11, and no check is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerAssignsBeforeNestedReads(String strategy) throws JmcCheckerException {
        assumeTrue(fieldAccessesAreLeftOut(), "the agent instruments field accesses");
        for (int i = 1; i <= 2; i++) {
            String where = strategy + ", check " + i;
            List<String> seen = new ArrayList<>();
            JmcCheckerConfiguration config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType(strategy)
                            .seed(1L)
                            .numIterations(3)
                            .build();
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    "statics", () -> seen.add(Programs.run(strategy))));
            assertFalse(seen.isEmpty(), where + ": no execution");
            assertEquals(Collections.nCopies(seen.size(), "10 11"), seen, where);
        }
    }

    /** The programs: one for each strategy, since the JVM initialises a class only once. */
    static final class Programs {
        private Programs() {}

        /** Returns the fields as the execution finds them, and changes both in a thread. */
        static String run(String strategy) {
            return switch (strategy) {
                case "random" ->
                        change(
                                OuterUnderRandom.x + " " + NestedUnderRandom.y,
                                () -> {
                                    OuterUnderRandom.x = 20;
                                    NestedUnderRandom.y = 50;
                                });
                case "pct" ->
                        change(
                                OuterUnderPct.x + " " + NestedUnderPct.y,
                                () -> {
                                    OuterUnderPct.x = 20;
                                    NestedUnderPct.y = 50;
                                });
                case "trust" ->
                        change(
                                OuterUnderTrust.x + " " + NestedUnderTrust.y,
                                () -> {
                                    OuterUnderTrust.x = 20;
                                    NestedUnderTrust.y = 50;
                                });
                default -> throw new IllegalArgumentException(strategy);
            };
        }

        private static String change(String found, Runnable body) {
            Thread thread = new Thread(body);
            thread.start();
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return found;
        }
    }

    /** Assigns its field, then creates a {@code NestedUnderRandom}. */
    static final class OuterUnderRandom {
        static int x;
        static NestedUnderRandom created;

        static {
            x = 10;
            created = new NestedUnderRandom();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class NestedUnderRandom {
        static int y;

        static {
            y = OuterUnderRandom.x + 1;
        }
    }

    /** Assigns its field, then creates a {@code NestedUnderPct}. */
    static final class OuterUnderPct {
        static int x;
        static NestedUnderPct created;

        static {
            x = 10;
            created = new NestedUnderPct();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class NestedUnderPct {
        static int y;

        static {
            y = OuterUnderPct.x + 1;
        }
    }

    /** Assigns its field, then creates a {@code NestedUnderTrust}. */
    static final class OuterUnderTrust {
        static int x;
        static NestedUnderTrust created;

        static {
            x = 10;
            created = new NestedUnderTrust();
        }
    }

    /** Its initialiser reads the outer class, whose initialiser is still running. */
    static final class NestedUnderTrust {
        static int y;

        static {
            y = OuterUnderTrust.x + 1;
        }
    }
}
