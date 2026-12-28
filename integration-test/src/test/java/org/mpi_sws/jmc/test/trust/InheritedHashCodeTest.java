package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/** A memory location does not depend on the {@code hashCode()} that the program gives its object. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InheritedHashCodeTest {

    private final List<Integer> read = new ArrayList<>();

    private JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder configuration, Consumer<IntConsumer> program)
            throws Exception {
        return new JmcModelChecker(configuration.numIterations(20).seed(1L).build())
                .check(new JmcFunctionalTestTarget("hashCode", () -> program.accept(read::add)));
    }

    private static JmcCheckerConfiguration.Builder trust(SchedulingPolicy policy) {
        return new JmcCheckerConfiguration.Builder().strategyType("trust").schedulingPolicy(policy);
    }

    /** The method reads a field, which is an access to a location itself. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void oneObject(SchedulingPolicy policy) throws Exception {
        JmcModelCheckerReport report =
                check(trust(policy), InheritedHashCodeProgram::oneObject);
        assertEquals(2, report.getTotalIterations());
        assertEquals(Set.of(0, 1), new TreeSet<>(read));
    }

    /** Accesses to different objects are not ordered with each other. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void twoEqualObjects(SchedulingPolicy policy) throws Exception {
        JmcModelCheckerReport report =
                check(trust(policy), InheritedHashCodeProgram::twoEqualObjects);
        assertEquals(1, report.getTotalIterations());
        assertEquals(List.of(0), read);
    }

    /** The check ends. */
    @ParameterizedTest
    @ValueSource(strings = {"trust-estimation", "wg-trust-estimation", "testor", "pestor",
        "abs-dag-estimation", "fj-pestor"})
    public void underAnEstimator(String estimator) throws Exception {
        check(
                new JmcCheckerConfiguration.Builder().strategyType(estimator),
                InheritedHashCodeProgram::oneObject);
        assertFalse(read.isEmpty());
    }
}
