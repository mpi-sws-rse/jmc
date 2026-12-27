package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * Trust runs an execution again to reach a point where it can go on differently. If the program
 * does not repeat the execution, the check has to end with a message, not with wrong numbers or by
 * hanging.
 *
 * <p>The correct programs come first: a check starts with the static fields that an earlier check of
 * the same JVM has left, and only its later executions run the initialisers again. So a check that
 * comes after one of the initialiser tests is refused as well.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class RepeatedExecutionTest {

    private final List<Integer> ends = new ArrayList<>();

    private JmcModelCheckerReport check(String what, SchedulingPolicy policy) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(100)
                                .seed(1L)
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "repeated", () -> RepeatedExecutionProgram.run(what, ends::add)));
    }

    /** The two orders of the lock. */
    @Order(1)
    @ParameterizedTest
    @CsvSource({
        "nothing, FIFO", "nothing, LIFO", "nothing, RANDOM",
        "pool, FIFO", "pool, LIFO", "pool, RANDOM"
    })
    public void repeats(String what, SchedulingPolicy policy) throws Exception {
        JmcModelCheckerReport report = check(what, policy);
        assertEquals(List.of(2, 2), ends);
        assertEquals(2, report.getTotalIterations());
        assertEquals(0, report.getBlockedIterations());
    }

    private void isNotRepeated(String what, SchedulingPolicy policy, String... parts) {
        String message =
                assertThrows(JmcCheckerException.class, () -> check(what, policy)).getMessage();
        assertTrue(message.contains("did not repeat an execution"), message);
        for (String part : parts) {
            assertTrue(message.contains(part), message);
        }
        assertEquals(List.of(2), ends, "the first execution is complete, the second one is not");
    }

    /**
     * The first execution initialises the class where main uses it, after the lock. Later ones do it
     * at their start.
     */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void initialiserAtAnotherMoment(SchedulingPolicy policy) {
        isNotRepeated(
                "initialiser " + policy,
                policy,
                "before: write of org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock.token by task 1",
                "now: write of the static field ",
                ".number by task 1");
    }

    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void initialiserAndPool(SchedulingPolicy policy) {
        isNotRepeated("pool, initialiser " + policy, policy, "now: write of the static field ");
    }

    /** Trust records no operation for the random number, but a step is taken for it. */
    @Order(2)
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void stepWithoutAnOperation(SchedulingPolicy policy) {
        isNotRepeated("random number", policy, "now: a step without a recorded operation");
    }

    /** The same field of the same class, but of the other object. */
    @Order(3)
    @Test
    public void otherObject() {
        isNotRepeated("other object", SchedulingPolicy.FIFO, "Cell.value by task 1");
    }
}
