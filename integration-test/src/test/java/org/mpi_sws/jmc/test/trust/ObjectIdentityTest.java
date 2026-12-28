package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.ToIntFunction;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Trust takes a field as part of one object: two objects that are equal have two fields, a field
 * stays the same one when the hash code of its object changes, and no method of the object is
 * called.
 *
 * <p>Trust ends by itself and runs each execution graph once, so the number of executions with
 * each result is compared. The random strategy does not use the locations of trust and shows
 * which results the program has.
 *
 * <p>Two increments {@code n = n + 1} of one field that exclude nothing have four graphs. Each
 * thread has a read R and a write W:
 *
 * <ul>
 *   <li>both read the initial 0, and either W1 or W2 is the last write: result 1, two graphs;
 *   <li>R2 reads from W1, or R1 reads from W2: result 2, two graphs. In each the write that is
 *       read comes first. It cannot be both, as each thread reads before it writes.
 * </ul>
 *
 * <p>The main thread reads after both joins and always sees the last write, which adds no graph.
 */
@JmcIgnoreInstrumentation
public class ObjectIdentityTest {

    private static final int ITERATIONS = 300;

    /** A bound that no exhaustive run of these programs reaches. */
    private static final int TRUST_BOUND = 1000;

    /** By result, the number of graphs of two increments that exclude nothing. */
    private static final Map<Integer, Integer> TWO_INCREMENTS = Map.of(1, 2, 2, 2);

    /** Runs a check, which must end, and returns how many executions gave each result. */
    private static Map<Integer, Integer> run(
            String strategy, int iterations, ToIntFunction<ObjectIdentityProgram> program) {
        List<Integer> results = new ArrayList<>();
        JmcCheckerConfiguration.Builder builder =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.FIFO)
                        .numIterations(iterations)
                        .seed(1L)
                        .reportPath("build/test-results/object-identity");
        JmcModelCheckerReport report =
                assertTimeoutPreemptively(
                        Duration.ofSeconds(60),
                        () ->
                                new JmcModelChecker(builder.build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "object-identity",
                                                        () -> results.add(runOnce(program)))));
        assertEquals(
                report.getTotalIterations().intValue(),
                results.size(),
                "executions that reached the end of the program");
        Map<Integer, Integer> counts = new TreeMap<>();
        results.forEach(r -> counts.merge(r, 1, Integer::sum));
        return counts;
    }

    private static int runOnce(ToIntFunction<ObjectIdentityProgram> program) {
        return program.applyAsInt(new ObjectIdentityProgram());
    }

    /** Trust runs exactly the given number of executions with each result. */
    private static void explored(
            Map<Integer, Integer> expected, ToIntFunction<ObjectIdentityProgram> program) {
        assertEquals(expected, run("trust", TRUST_BOUND, program), "executions by result");
    }

    /** The random strategy finds exactly the given results. */
    private static void sampled(
            Set<Integer> expected, ToIntFunction<ObjectIdentityProgram> program) {
        assertEquals(expected, run("random", ITERATIONS, program).keySet(), "results");
    }

    /**
     * The two writes are to different fields, so nothing orders them: one graph, with result 2.
     * If the objects shared a location, the two orders of the writes would be two graphs.
     */
    @Test
    public void writesToEqualObjectsTrust() {
        explored(Map.of(2, 1), ObjectIdentityProgram::writesToEqualObjects);
    }

    @Test
    public void writesToEqualObjectsRandom() {
        sampled(Set.of(2), ObjectIdentityProgram::writesToEqualObjects);
    }

    /**
     * Each lock is taken by one thread only, which adds no graph and excludes nothing: the graphs
     * are those of the two increments. If the locks shared a location, one critical section would
     * come after the other, and the result 1 would be missed.
     */
    @Test
    public void incrementsUnderEqualLocksTrust() {
        explored(TWO_INCREMENTS, ObjectIdentityProgram::incrementsUnderEqualLocks);
    }

    @Test
    public void incrementsUnderEqualLocksRandom() {
        sampled(Set.of(1, 2), ObjectIdentityProgram::incrementsUnderEqualLocks);
    }

    /**
     * The elements of the list are not accesses that JMC sees, so the graphs are those of the two
     * increments. In the first execution the first thread ends before the second one adds its
     * element. If that moved the field to another location, the accesses of the two threads would
     * not conflict, and this one execution would be the only one.
     */
    @Test
    public void incrementsInAChangingListTrust() {
        explored(TWO_INCREMENTS, ObjectIdentityProgram::incrementsInAChangingList);
    }

    @Test
    public void incrementsInAChangingListRandom() {
        sampled(Set.of(1, 2), ObjectIdentityProgram::incrementsInAChangingList);
    }

    /**
     * The read sees the initial 0 or the write: one graph each. The program does not call
     * {@code hashCode()}; a call by the strategy would be one more read of the field.
     */
    @Test
    public void readOfTheHashedFieldTrust() {
        explored(Map.of(0, 1, 1, 1), ObjectIdentityProgram::readOfTheHashedField);
    }

    @Test
    public void readOfTheHashedFieldRandom() {
        sampled(Set.of(0, 1), ObjectIdentityProgram::readOfTheHashedField);
    }

    /** The graphs are those of the two increments. A call of a method of the object would throw. */
    @Test
    public void incrementsInARefusingObjectTrust() {
        explored(TWO_INCREMENTS, ObjectIdentityProgram::incrementsInARefusingObject);
    }

    @Test
    public void incrementsInARefusingObjectRandom() {
        sampled(Set.of(1, 2), ObjectIdentityProgram::incrementsInARefusingObject);
    }
}
