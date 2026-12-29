package org.mpi_sws.jmc.test.outside;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

/**
 * A set-up in static fields that the check would lose is refused also when the agent manages static
 * initialization. Skipped if it does not (task testManagedStatics).
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OutsideManagedStaticsTest {

    @BeforeEach
    void onlyWithManagedStatics() {
        assumeTrue("on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)));
    }

    private static void check(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(5)
                                .build())
                .check(new JmcFunctionalTestTarget("statics", program));
    }

    private static void assertRefused(
            String field, String strategy, JmcFunctionalTestTarget.Target program) {
        assertRefused(field, "written", strategy, program);
    }

    private static void assertRefused(
            String field, String use, String strategy, JmcFunctionalTestTarget.Target program) {
        assertEquals(
                "not supported: the static field "
                        + OutsideManagedStaticsPrograms.class.getName()
                        + "$"
                        + field
                        + ", which instrumented code outside a check has "
                        + use
                        + ": every execution sets"
                        + " it again; move that code into the check (a set-up, or an assertion after an"
                        + " earlier check)",
                assertThrows(JmcCheckerException.class, () -> check(strategy, program)).getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aFieldOfAClassWithoutAnInitializer(String strategy) {
        OutsideManagedStaticsPrograms.setPlain();
        assertRefused("Plain.limit", strategy, OutsideManagedStaticsPrograms::plain);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aSetUpAfterAnEarlierCheck(String strategy) throws JmcCheckerException {
        // Reads nothing that a set-up has written: the other parameters may have run before.
        check(strategy, OutsideManagedStaticsPrograms.Later::new);
        OutsideManagedStaticsPrograms.setLater();
        assertRefused("Later.limit", strategy, OutsideManagedStaticsPrograms::later);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aReadInAnEnum(String strategy) {
        OutsideManagedStaticsPrograms.setByEnum();
        assertRefused("ByEnum.limit", strategy, OutsideManagedStaticsPrograms::byEnum);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aSetUpInAClassThatIsNotInstrumented(String strategy) {
        OutsideManagedStaticsPrograms.ByOthers.limit = 5;
        assertRefused("ByOthers.limit", strategy, OutsideManagedStaticsPrograms::byOthers);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void reflection(String strategy) throws ReflectiveOperationException {
        OutsideManagedStaticsPrograms.setReflected();
        assertRefused("Reflected.limit", strategy, OutsideManagedStaticsPrograms::reflected);
        OutsideManagedStaticsPrograms.setByEnum();
        assertRefused("ByEnum.limit", strategy, OutsideManagedStaticsPrograms::readByReflection);
    }

    /** As a method does that runs before each test. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void theValueThatEveryExecutionBeginsWith(String strategy) throws JmcCheckerException {
        OutsideManagedStaticsPrograms.resetCounter(0);
        check(strategy, OutsideManagedStaticsPrograms::count);
        OutsideManagedStaticsPrograms.resetCounter(7);
        assertRefused("Counter.count", strategy, OutsideManagedStaticsPrograms::count);
        OutsideManagedStaticsPrograms.resetCounter(0);
        check(strategy, OutsideManagedStaticsPrograms::count);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anObjectThatReflectionGives(String strategy) throws Exception {
        // A class with an initializer can be used outside a check only after a check.
        check(strategy, OutsideManagedStaticsPrograms.Listed::new);
        OutsideManagedStaticsPrograms.addToTheListByReflection();
        assertRefused("Listed.all", "read", strategy, OutsideManagedStaticsPrograms::listed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aWriteThatJavaRefuses(String strategy) throws Exception {
        check(strategy, OutsideManagedStaticsPrograms.Fixed::new);
        assertThrows(
                IllegalAccessException.class, OutsideManagedStaticsPrograms::failToSetFixed);
        check(strategy, OutsideManagedStaticsPrograms::fixed);
    }
}
