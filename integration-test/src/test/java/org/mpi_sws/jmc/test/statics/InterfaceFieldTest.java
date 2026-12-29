package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.fieldOfInterface;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * Static fields of interfaces, under an agent that does not manage static initialisation. A field
 * of an interface is final and never set again, so an object in it keeps what earlier executions
 * have done to it. A check in which instrumented code uses such a field ends as not supported
 * after the execution that does, the first one here. The declaration decides, not the type of the
 * field: every field counts that is no compile-time constant.
 *
 * <p>The methods can share a JVM. A refusal is one of the running check only.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InterfaceFieldTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    /** Asserts that a check is refused in its first execution, for a field of the interface. */
    private static void refused(String strategy, Class<?> type, Supplier<Integer> program) {
        assertEquals(fieldOfInterface(type), refusalIn(1, strategy, List.of(), program));
    }

    /**
     * Under the second and third strategy the list has an element already, and the program fails.
     * The refusal is reported in place of that failure, which Java does not have.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void list(String strategy) {
        refused(
                strategy,
                InterfaceFieldPrograms.WithList.class,
                InterfaceFieldPrograms::list);
    }

    /** A later check that uses no interface passes. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void laterCheckWithoutAnInterface(String strategy) throws JmcCheckerException {
        refused(
                strategy,
                InterfaceFieldPrograms.WithList.class,
                InterfaceFieldPrograms::list);
        assertTwoRacyChecksInitial(strategy, 1, InterfaceFieldPrograms::harmless);
    }

    /** 5, "x", and 5 + 1 from the default method: the compiler has put the constants in place. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void constants(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "5x 6", InterfaceFieldPrograms::constants);
        assertFalse(
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(
                        InterfaceFieldPrograms.Constants.class.getName()));
    }

    /** The value 3 is right in every execution; the check is refused by the declaration. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void number(String strategy) {
        refused(
                strategy,
                InterfaceFieldPrograms.WithNumber.class,
                InterfaceFieldPrograms::number);
    }

    /** The access names a class that inherits the field; the message names the interface. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void throughClass(String strategy) {
        refused(
                strategy,
                InterfaceFieldPrograms.Parent.class,
                InterfaceFieldPrograms::throughClass);
    }

    /** The access names an interface that inherits the field and has no initialiser. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void throughInterface(String strategy) {
        refused(
                strategy,
                InterfaceFieldPrograms.Parent.class,
                InterfaceFieldPrograms::throughInterface);
    }

    /** An access to a final field of the own type is no event, but is seen all the same. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inDefaultMethod(String strategy) {
        refused(
                strategy,
                InterfaceFieldPrograms.ReadsInDefault.class,
                InterfaceFieldPrograms::inDefaultMethod);
    }

    /** As the test before, in a static method. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inStaticMethod(String strategy) {
        refused(
                strategy,
                InterfaceFieldPrograms.ReadsInStatic.class,
                InterfaceFieldPrograms::inStaticMethod);
    }

    /** The JVM initialises the interface in the check, but no code of the program reads it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialisedAndNotRead(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 1, InterfaceFieldPrograms::unread);
        assertTrue(
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(
                        InterfaceFieldPrograms.Unread.class.getName()));
    }

    /**
     * Pins a limit: an interface that is marked to be ignored does not register, so its use is
     * not seen. Java gives 1 in every execution; the list keeps the elements of the earlier ones.
     */
    @Test
    void ignoredInterfaceKeepsItsObject() throws JmcCheckerException {
        assertEquals(List.of(1, 2, 3), observe("random", 3, InterfaceFieldPrograms::ignored));
        assertFalse(
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(
                        InterfaceFieldPrograms.Ignored.class.getName()));
    }

    /** Pins a limit: which field a call of reflection reads is not known. Java gives 1. */
    @Test
    void readByReflectionIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 2, 3), observe("random", 3, InterfaceFieldPrograms::byReflection));
    }

    /** Pins a documented limit: the agent leaves an enum out. Java gives 1. */
    @Test
    void readByAnEnumIsNotSeen() throws JmcCheckerException {
        assertEquals(List.of(1, 2, 3), observe("random", 3, InterfaceFieldPrograms::byEnum));
    }
}
