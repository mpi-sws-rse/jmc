package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Reads and writes of fields and array elements without a field or array instruction: those by {@code
 * java.lang.reflect.Field} are events, the others are refused.
 */
@JmcIgnoreInstrumentation
public class FieldAccessTest {

    /** What {@link FieldAccessPrograms#types} gives in Java. */
    static final String TYPES =
            "truetrue 11 c99 33.0 44.0 81985529216486895 1.51.5 2.5 text false9x8765.04.0null";

    static JmcModelCheckerReport check(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(strategy.equals("random") || strategy.equals("pct") ? 200 : 0)
                                .timeout(Duration.ofSeconds(120))
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build())
                .check(new JmcFunctionalTestTarget("fields", program));
    }

    /** What the check has not seen, without what a call before it, by another test, has left for all checks of the JVM. */
    private static String incomplete(JmcModelCheckerReport report) {
        if (report.getIncomplete() == null) {
            return null;
        }
        String own =
                Arrays.stream(report.getIncomplete().split("; "))
                        .filter(note -> !note.endsWith(", called outside a check or in a static initializer"))
                        .collect(Collectors.joining("; "));
        return own.isEmpty() ? null : own;
    }

    static void refused(String strategy, String name, JmcFunctionalTestTarget.Target program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program), strategy);
        assertEquals("not supported: " + name, e.getMessage(), strategy);
    }

    static Set<Object> results(String strategy, Supplier<Object> program) throws JmcCheckerException {
        Set<Object> found = new TreeSet<>();
        check(strategy, () -> found.add(program.get()));
        return found;
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "java.lang.invoke.VarHandle.get",
                "java.lang.invoke.VarHandle.setOpaque",
                "java.lang.invoke.VarHandle.getAcquire",
                "java.lang.invoke.VarHandle.getAndAdd",
                "java.lang.invoke.VarHandle.compareAndSet",
                "java.lang.invoke.VarHandle.weakCompareAndSetPlain",
                "java.lang.invoke.VarHandle.compareAndExchange",
                "java.lang.invoke.VarHandle.toMethodHandle",
                "sun.misc.Unsafe.getInt(Object, long)",
                "sun.misc.Unsafe.putIntVolatile(Object, long, int)",
                "sun.misc.Unsafe.compareAndSwapInt(Object, long, int, int)",
                "sun.misc.Unsafe.getAndAddInt(Object, long, int)",
                "java.lang.reflect.Array.getInt(Object, int)",
                "java.lang.reflect.Array.set(Object, int, Object)",
                "java.lang.invoke.MethodHandle.invokeExact on a handle to a field",
                "java.lang.invoke.MethodHandle.invoke on a handle to a field",
                "java.lang.invoke.MethodHandle.invokeWithArguments(Object[]) on a handle to a field",
                "java.lang.invoke.MethodHandle.invokeExact on a handle that is not a direct one to a method",
                "java.lang.invoke.MethodHandle.invokeExact on a handle to a method of MethodHandleImpl$ArrayAccessor",
                "java.lang.invoke.MethodHandle.invoke on a handle to a method of MethodHandleImpl$ArrayAccessor",
                "java.lang.invoke.MethodHandle.invoke on a handle to a method of Field"
            })
    void refusedCalls(String name) {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            refused(strategy, name, () -> FieldAccessPrograms.go(() -> FieldAccessPrograms.call(name)));
        }
        for (String strategy : new String[] {"must", "mp-state"}) {
            refused(strategy, name, () -> FieldAccessPrograms.inProcess(name));
        }
    }

    /** The handle was made before the check, where nothing is refused. */
    @Test
    void handleMadeBeforeTheCheck() throws Exception {
        MethodHandle getter =
                MethodHandles.lookup().findGetter(FieldAccessPrograms.Cell.class, "n", int.class);
        refused(
                "trust",
                "java.lang.invoke.MethodHandle.invoke on a handle to a field",
                () -> FieldAccessPrograms.invokes(getter));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void harmlessCalls(String strategy) throws JmcCheckerException {
        assertNull(incomplete(check(strategy, FieldAccessPrograms::harmless)));
    }

    /** Not refused; trust still says that it does not see what the handle does with the array. */
    @Test
    void lengthOfAnArray() throws JmcCheckerException {
        assertNull(incomplete(check("random", FieldAccessPrograms::length)));
        assertEquals(
                "array elements not tracked in java.lang.invoke.MethodHandle.invokeExact",
                incomplete(check("trust", FieldAccessPrograms::length)));
    }

    /** A call outside a check, such as one of an earlier test, does not count for these tests. */
    @Test
    void aNoteFromBefore() throws JmcCheckerException {
        FieldAccessPrograms.sharedArguments();
        JmcModelCheckerReport report = check("trust", FieldAccessPrograms::harmless);
        // Classes that ran before in this JVM can have left notes of their own.
        String note = report.getIncomplete();
        assertTrue(
                note.contains(
                        "java.lang.invoke.MethodHandle.invokeWithArguments"
                                + ", called outside a check or in a static initializer"),
                note);
        assertNull(incomplete(report));
    }

    @Test
    void arrayOfArguments() throws JmcCheckerException {
        assertEquals(
                "array elements not tracked in java.lang.invoke.MethodHandle.invokeWithArguments",
                incomplete(check("trust", FieldAccessPrograms::sharedArguments)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void writeAsFirstAccess(String strategy) throws JmcCheckerException {
        assertEquals(Set.of(0, 1), results(strategy, () -> FieldAccessPrograms.writesFirst(true)));
    }

    /** As with a field instruction, an update is lost in some executions. */
    @ParameterizedTest
    @CsvSource({
        "random, reflection", "random, boxed", "random, mixed", "random, lambda",
        "pct, reflection", "pct, boxed", "pct, mixed", "pct, lambda",
        "trust, reflection", "trust, boxed", "trust, mixed", "trust, lambda"
    })
    void reflectionIsAnEvent(String strategy, String how) throws JmcCheckerException {
        assertEquals(Set.of(1, 2), results(strategy, () -> FieldAccessPrograms.adds(how)));
    }

    @Test
    void sameExecutionsAsAFieldInstruction() throws JmcCheckerException {
        int direct = check("trust", () -> FieldAccessPrograms.adds("direct")).getTotalIterations();
        for (String how : new String[] {"reflection", "boxed", "mixed", "lambda"}) {
            assertEquals(
                    direct, check("trust", () -> FieldAccessPrograms.adds(how)).getTotalIterations(), how);
        }
        // under trust the initialiser must have run before the check
        check("random", () -> FieldAccessPrograms.addsToStatic(false));
        assertEquals(
                check("trust", () -> FieldAccessPrograms.addsToStatic(false)).getTotalIterations(),
                check("trust", () -> FieldAccessPrograms.addsToStatic(true)).getTotalIterations());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void staticFieldByReflection(String strategy) throws JmcCheckerException {
        assertEquals(Set.of(8, 9), results(strategy, () -> FieldAccessPrograms.addsToStatic(true)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void valuesAndExceptionsAreThoseOfJava(String strategy) throws JmcCheckerException {
        assertEquals(Set.of(TYPES), results(strategy, FieldAccessPrograms::types));
        assertEquals(
                Set.of("NullPointerException IllegalArgumentException NullPointerException IllegalArgumentException"
                                + " IllegalArgumentException IllegalArgumentException "),
                results(strategy, FieldAccessPrograms::failures));
    }

    @Test
    void finalFieldAndSerializableReference() {
        refused(
                "trust",
                "a write to the final field " + FieldAccessPrograms.Cell.class.getName() + ".fixed by reflection",
                FieldAccessPrograms::writesFinal);
        refused("trust", "java.lang.reflect.Field.get(Object)", FieldAccessPrograms::serializable);
    }

    /** A process of a program with messages: the rule for static fields sees the write by reflection. */
    @Test
    void staticWriteOfAProcess() {
        assumeFalse(
                "on".equals(System.getProperty("jmc.managedStatics")),
                "mp-state then refuses the first use of the class, before the write");
        String direct =
                assertThrows(
                                JmcCheckerException.class,
                                () -> check("mp-state", () -> FieldAccessPrograms.processWritesStatic(false)))
                        .getMessage();
        String reflection =
                assertThrows(
                                JmcCheckerException.class,
                                () -> check("mp-state", () -> FieldAccessPrograms.processWritesStatic(true)))
                        .getMessage();
        assertEquals(direct, reflection);
    }

    /**
     * JMC's own classes use such calls too. The agent leaves these classes as they are, and a check whose
     * threads and processes run them is not refused.
     */
    @Test
    void jmcItself() throws Exception {
        for (String name :
                new String[] {
                    "api.mp.MpThread",
                    "api.util.concurrent.JmcThread",
                    "mp.state.ValueKey",
                    "mp.summary.MpValueEncoder",
                    "mp.summary.PairingCheck",
                    "runtime.JmcFieldAccess",
                    "runtime.JmcRuntimeUtils",
                    "runtime.StaticInit",
                    "strategies.jmt.FieldLocation",
                    "strategies.must.MustStrategy",
                    "strategies.state.StateStrategy"
                }) {
            for (Method m : Class.forName("org.mpi_sws.jmc." + name).getDeclaredMethods()) {
                assertFalse(m.getName().startsWith("jmc$call$"), name + "." + m.getName());
            }
        }
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            check(strategy, FieldAccessPrograms::startsSubclass);
        }
        for (String strategy : new String[] {"must", "mp-state"}) {
            check(strategy, FieldAccessPrograms::processes);
        }
    }
}
