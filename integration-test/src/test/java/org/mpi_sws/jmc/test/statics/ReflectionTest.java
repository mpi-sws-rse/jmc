package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.StaticInit;

/**
 * {@code Class.forName} and the access to a static field by reflection initialise a class as in
 * Java, in every execution. The tests are skipped if the agent of the JVM does not manage static
 * initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class ReflectionTest {

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
        InitialiserLog.take();
    }

    /** Asserts that every execution of two checks of the program leaves these notes. */
    private static void assertNotes(String strategy, List<String> notes, Runnable program)
            throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy,
                notes,
                () -> {
                    program.run();
                    return InitialiserLog.take();
                });
    }

    /** The lookup by name initialises the class before it returns. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void forNameInitialises(String strategy) throws JmcCheckerException {
        assertNotes(
                strategy,
                List.of("before", "initialiser", "found", "x is 3"),
                ReflectionPrograms::forName);
    }

    /** So does the lookup with a loader that is asked to. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void forNameWithLoaderInitialises(String strategy) throws JmcCheckerException {
        assertNotes(
                strategy,
                List.of("before", "initialiser", "found", "x is 3"),
                () -> ReflectionPrograms.forNameWithLoader(true));
    }

    /** A lookup that is asked not to initialise the class leaves it to the first use. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void forNameWithoutInitialisation(String strategy) throws JmcCheckerException {
        assertNotes(
                strategy,
                List.of("before", "found", "initialiser", "x is 3"),
                () -> ReflectionPrograms.forNameWithLoader(false));
    }

    /** For each type, a read by reflection is the first use, and finds the initial value. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void reflectiveReadFindsInitialValue(String strategy) throws JmcCheckerException {
        Map<String, Object> initial =
                Map.of(
                        "object", "initial",
                        "number", 5,
                        "wide", 0x0123456789ABCDEFL,
                        "real", 2.5,
                        "flag", true);
        for (Map.Entry<String, Object> field : initial.entrySet()) {
            String name = field.getKey();
            assertTwoRacyChecksInitial(
                    strategy, field.getValue(), () -> ReflectionPrograms.readsFirst(name));
        }
        assertTwoRacyChecksInitial(strategy, (Object) 5, ReflectionPrograms::readsBoxedFirst);
    }

    /**
     * For each type, a write by reflection is the first use: the class is initialised before it,
     * so that a direct read finds the written value, and another field is initial.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void reflectiveWriteIsVisible(String strategy) throws JmcCheckerException {
        Map<String, Object> written =
                Map.of(
                        "object", "written",
                        "number", 9,
                        "wide", 0x7EDCBA9876543210L,
                        "real", -0.125,
                        "flag", false);
        for (Map.Entry<String, Object> field : written.entrySet()) {
            String name = field.getKey();
            assertTwoRacyChecksInitial(
                    strategy,
                    field.getValue() + " 6",
                    () -> ReflectionPrograms.writesFirst(name));
        }
    }

    /** The access to instance fields gets its object and its value. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void reflectiveAccessToInstanceFields(String strategy) throws JmcCheckerException {
        long before = 0x0123456789ABCDEFL;
        long after = 0x7EDCBA9876543210L;
        assertTwoRacyChecksInitial(
                strategy,
                "initial 5 " + before + " 2.5 true written 9 " + after + " -0.125 false",
                ReflectionPrograms::instanceFields);
    }

    /** The access to an instance field, here without an object, does not initialise the class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void reflectiveAccessToInstanceFieldInitialisesNothing(String strategy)
            throws JmcCheckerException {
        assertNotes(
                strategy,
                List.of("read fails", "write fails", "initialiser", "x is 3"),
                ReflectionPrograms::instanceFieldWithoutObject);
    }

    /** Java refuses the write of a static final field, and the field keeps its object. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void reflectiveWriteOfAFinalFieldFails(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy,
                "IllegalAccessException, same object",
                ReflectionPrograms::writesFinal);
    }

    /** The write that Java refuses is a use of the class all the same, and initialises it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void failingWriteOfAFinalFieldInitialises(String strategy) throws JmcCheckerException {
        assertNotes(
                strategy,
                List.of("before", "initialiser", "write fails", "found initial"),
                ReflectionPrograms::writesFinalFirst);
    }

    /** Static fields that every execution sets again: also a final one that is no constant. */
    @ParameterizedTest
    @CsvSource({"assigned", "unassigned", "FIXED"})
    void setsAgain(String name) {
        assertTrue(StaticInit.setsAgain(ReflectionPrograms.Mixed.class, name));
    }

    /** A constant, a field of an object, and a name that is no field. */
    @ParameterizedTest
    @CsvSource({"CONSTANT", "instance", "missing"})
    void doesNotSetAgain(String name) {
        assertFalse(StaticInit.setsAgain(ReflectionPrograms.Mixed.class, name));
    }

    /** Types whose static fields JMC does not manage. */
    @Test
    void doesNotSetAgainForOtherTypes() {
        assertFalse(StaticInit.setsAgain(ReflectionPrograms.WithField.class, "FIELD"));
        assertFalse(StaticInit.setsAgain(InitialiserLog.class, "NOTES"), "not instrumented");
        assertFalse(StaticInit.setsAgain(Integer.class, "MAX_VALUE"), "of the platform");
        assertFalse(StaticInit.setsAgain(StaticInit.class, "SUPPORTED"), "of JMC");
    }
}
