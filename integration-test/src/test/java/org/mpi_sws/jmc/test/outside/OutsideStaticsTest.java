package org.mpi_sws.jmc.test.outside;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

/** A set-up in static fields is refused if the check would lose it, and only then. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OutsideStaticsTest {

    /** Classes with an initializer cannot be used in a set-up then; see OutsideManagedStaticsTest. */
    @BeforeEach
    void unlessStaticsAreManaged() {
        assumeFalse("on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)));
    }

    private static final List<String> STRATEGIES = List.of("random", "pct", "trust");

    private static void check(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(5)
                                .build())
                .check(new JmcFunctionalTestTarget("statics", program));
    }

    private static void refused(String field, String use, JmcFunctionalTestTarget.Target program) {
        for (String strategy : STRATEGIES) {
            assertEquals(
                    "not supported: the static field "
                            + OutsideStaticsPrograms.class.getName()
                            + "$"
                            + field
                            + (use.startsWith("whose") ? ", " : ", which instrumented code outside a check has ")
                            + use
                            + ": every execution sets it again; move that code into the check (a"
                            + " set-up, or an assertion after an earlier check)",
                    assertThrows(JmcCheckerException.class, () -> check(strategy, program))
                            .getMessage());
        }
    }

    @ParameterizedTest
    @CsvSource({
        "written, Written.limit, written", "written object, WrittenObject.name, written",
        "listeners, Listeners.ALL, read", "reflected final, ReflectedFinal.ALL, read",
        "reflected, Reflected.all, read", "enum initializer, WrittenByEnum.limit, written",
        "interface initializer, WrittenByInterface.limit, written", "lock, Lock.LOCK, read", "atomic, Count.COUNT, read",
        "array, Cells.CELLS, read", "inherited, Parent.inherited, read",
        "object, Single.INSTANCE, read", "local, User.USER, read", "mark, Mark.NONE, read",
        "empty, Empty.CELLS, read", "days, Days.DAYS, read", "bound, Bound.SIZE, read",
        "handle, Handle.LIMIT, read", "setter, Setter.LIMIT, read",
        "before super, BeforeSuper.limit, written",
        "view, View.VIEW, whose class has a field ALL that instrumented code outside a check has read"
    })
    void aLostSetUpIsRefused(String how, String field, String use) {
        OutsideStaticsPrograms.setUp(how);
        refused(field, use, () -> OutsideStaticsPrograms.check(how));
    }

    @Test
    void anObjectThatTheSetUpKeepsIsRefused() {
        List<Integer> old = OutsideStaticsPrograms.keep();
        refused("Kept.buffer", "read", () -> OutsideStaticsPrograms.useBoth(old));
    }

    @Test
    void aReadInAnotherThreadIsRefused() {
        OutsideStaticsPrograms.setUp("written");
        refused("Written.limit", "written", OutsideStaticsPrograms::readInAThread);
    }

    @ParameterizedTest
    @ValueSource(strings = {"constants", "log", "initializer", "switch", "unused"})
    void aSetUpThatLosesNothingPasses(String how) throws Exception {
        for (String strategy : STRATEGIES) {
            OutsideStaticsPrograms.setUp(how);
            check(strategy, () -> OutsideStaticsPrograms.check(how));
        }
    }

    /** Nothing of the set-up is lost, but every execution has the same list. */
    @Test
    void aFieldOfAnInterfaceIsRefused() {
        JmcFunctionalTestTarget.Target program = () -> OutsideStaticsPrograms.check("interface");
        for (String strategy : STRATEGIES) {
            OutsideStaticsPrograms.setUp("interface");
            assertEquals(
                    "not supported: class "
                            + OutsideStaticsPrograms.Names.class.getName()
                            + " is an interface with a field that is not a constant",
                    assertThrows(
                                    JmcCheckerException.class,
                                    () -> check(strategy, program))
                            .getMessage());
        }
    }
}
