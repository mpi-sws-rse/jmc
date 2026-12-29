package org.mpi_sws.jmc.test.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * {@link JmcRuntimeUtils#isRegisteredWithStaticInitializer} for classes that the agent has seen,
 * beside what three executions of a program that increments a static field find in the field.
 */
@JmcIgnoreInstrumentation
public class StaticFieldsSetAgainTest {

    /** The name of the class that holds the classes with the fields, with a dollar sign. */
    private static final String OUTER =
            "org.mpi_sws.jmc.test.instrumentation.StaticFieldsProgram$";

    /** Runs the program three times in one check and returns the values it returned. */
    private static List<Integer> values(IntSupplier program) throws Exception {
        List<Integer> values = new ArrayList<>();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(3)
                                .strategyType("random")
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "static-fields", () -> values.add(program.getAsInt())));
        return values;
    }

    /** The answer for a class, which is the same for its name with dots and with slashes. */
    private static void answers(boolean expected, String name) {
        assertEquals(expected, JmcRuntimeUtils.isRegisteredWithStaticInitializer(name));
        assertEquals(
                expected,
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(name.replace('.', '/')));
    }

    /** With a static initializer: not registered before the first use, registered after it. */
    @Test
    void classWithInitializer() throws Exception {
        String name = OUTER + "WithInitializer";
        assertFalse(JmcRuntimeUtils.isRegisteredWithStaticInitializer(name));
        assertEquals(List.of(11, 11, 11), values(StaticFieldsProgram::withInitializer));
        answers(true, name);
    }

    /**
     * The class is registered, but its static initializer assigns only one of the two fields. That
     * field is set again when each later iteration starts; in the other, which is declared
     * without an initial value, each iteration finds what the earlier one wrote.
     */
    @Test
    void fieldWithoutInitialValueInAClassWithInitializer() throws Exception {
        String name = OUTER + "Mixed";
        assertFalse(JmcRuntimeUtils.isRegisteredWithStaticInitializer(name));
        List<Integer> assigned = new ArrayList<>();
        List<Integer> notAssigned =
                values(
                        () -> {
                            assigned.add(StaticFieldsProgram.mixedAssigned());
                            return StaticFieldsProgram.mixedNotAssigned();
                        });
        answers(true, name);
        assertEquals(List.of(2, 2, 2), assigned);
        assertEquals(List.of(1, 2, 3), notAssigned);
    }

    /** Without a static initializer: each execution finds what the earlier one wrote. */
    @Test
    void classWithoutInitializer() throws Exception {
        assertEquals(List.of(1, 2, 3), values(StaticFieldsProgram::withoutInitializer));
        answers(false, OUTER + "WithoutInitializer");
    }

    /** An enum is not instrumented: each execution finds what the earlier one wrote. */
    @Test
    void enumWithStaticField() throws Exception {
        assertEquals(List.of(1, 2, 3), values(StaticFieldsProgram::ofAnEnum));
        answers(false, OUTER + "Constants");
    }

    /**
     * An interface with an initializer is registered, but its array stays the same object: the
     * first use in a check ends the check as not supported.
     */
    @Test
    void interfaceWithInitializer() throws Exception {
        String name = OUTER + "WithConstant";
        assertFalse(JmcRuntimeUtils.isRegisteredWithStaticInitializer(name));
        JmcCheckerException refusal =
                assertThrows(
                        JmcCheckerException.class,
                        () -> values(StaticFieldsProgram::ofAnInterface));
        assertEquals(
                "not supported: class "
                        + name
                        + " is an interface with a field that is not a constant",
                refusal.getMessage());
        answers(true, name);
    }

    /**
     * The answer is a snapshot: while the superclass is initialised, the subclass is not yet
     * registered, though the superclass uses a field of it; later it is.
     */
    @Test
    void subclassUsedByTheInitializerOfItsSuperclass() throws Exception {
        assertEquals(List.of(2, 2, 2), values(StaticFieldsProgram::ofASubclass));
        assertEquals(Boolean.FALSE, StaticFieldsProgram.Answers.duringBase);
        assertEquals(Boolean.TRUE, StaticFieldsProgram.Answers.afterChild);
        answers(true, OUTER + "Child");
    }
}
