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
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * {@link JmcRuntimeUtils#isRegisteredWithStaticInitializer} for classes that the agent has seen,
 * beside what three executions of a program that increments a static field find in the field.
 *
 * <p>By default the static initializer of a class registers the class and runs again when a later
 * execution starts; a field that it does not assign is left alone. If the agent manages static
 * initialization, no class registers: at the first use in each execution the runtime stores the
 * initial value of every static field, 0 for one that is declared without, and then runs the
 * initializer. An enum is left to the JVM in both modes.
 */
@JmcIgnoreInstrumentation
public class StaticFieldsSetAgainTest {

    /** The name of the class that holds the classes with the fields, with a dollar sign. */
    private static final String OUTER =
            "org.mpi_sws.jmc.test.instrumentation.StaticFieldsProgram$";

    /** Whether the agent of this JVM manages static initialization. */
    private static final boolean MANAGED =
            "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY));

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

    /**
     * With a static initializer: not registered before the first use, registered after it by
     * default. In both modes each execution finds the initial 10 and adds one.
     */
    @Test
    void classWithInitializer() throws Exception {
        String name = OUTER + "WithInitializer";
        assertFalse(JmcRuntimeUtils.isRegisteredWithStaticInitializer(name));
        assertEquals(List.of(11, 11, 11), values(StaticFieldsProgram::withInitializer));
        answers(!MANAGED, name);
    }

    /**
     * The static initializer assigns only one of the two fields. That field has its initial 1 in
     * each execution in both modes, and one is added. In the other, which is declared without an
     * initial value, each execution by default finds what the earlier one wrote; with managed
     * static initialization it finds 0, as in Java.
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
        answers(!MANAGED, name);
        assertEquals(List.of(2, 2, 2), assigned);
        assertEquals(MANAGED ? List.of(1, 1, 1) : List.of(1, 2, 3), notAssigned);
    }

    /**
     * Without a static initializer: by default each execution finds what the earlier one wrote;
     * with managed static initialization it finds 0, as in Java.
     */
    @Test
    void classWithoutInitializer() throws Exception {
        assertEquals(
                MANAGED ? List.of(1, 1, 1) : List.of(1, 2, 3),
                values(StaticFieldsProgram::withoutInitializer));
        answers(false, OUTER + "WithoutInitializer");
    }

    /**
     * The initializer of an enum runs once in both modes, so the second execution would find what
     * the first one wrote: the first use in a check ends the check as not supported.
     */
    @Test
    void enumWithStaticField() {
        JmcCheckerException refusal =
                assertThrows(
                        JmcCheckerException.class, () -> values(StaticFieldsProgram::ofAnEnum));
        assertEquals(
                "not supported: enum "
                        + OUTER
                        + "Constants has the static field x that can change (it is not final): a"
                        + " static field of an enum is not set again in every execution, so a"
                        + " change in one execution is seen by the next",
                refusal.getMessage());
        answers(false, OUTER + "Constants");
    }

    /**
     * The array of an interface stays the same object in both modes, also if the interface is
     * registered: the first use in a check ends the check as not supported.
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
        answers(!MANAGED, name);
    }

    /**
     * The answer is a snapshot: while the superclass is initialised, the subclass is not yet
     * registered, though the superclass uses a field of it; later it is, by default. In both modes
     * the initializer of the subclass runs after that of the superclass and assigns 1, and one is
     * added.
     */
    @Test
    void subclassUsedByTheInitializerOfItsSuperclass() throws Exception {
        assertEquals(List.of(2, 2, 2), values(StaticFieldsProgram::ofASubclass));
        assertEquals(Boolean.FALSE, StaticFieldsProgram.Answers.duringBase);
        assertEquals(!MANAGED, StaticFieldsProgram.Answers.afterChild);
        answers(!MANAGED, OUTER + "Child");
    }
}
