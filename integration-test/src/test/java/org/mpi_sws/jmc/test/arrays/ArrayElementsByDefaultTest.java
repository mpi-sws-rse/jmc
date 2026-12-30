package org.mpi_sws.jmc.test.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Trust explores the orders of accesses to array elements, or says that it has not. */
@JmcIgnoreInstrumentation
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ArrayElementsByDefaultTest {

    /** What a library has got in one test, of an earlier class too, counts for every later check of the JVM. */
    @BeforeEach
    @AfterEach
    void forgetTheLibraries() throws ReflectiveOperationException {
        Field kept = Class.forName("org.mpi_sws.jmc.runtime.JmcArrays").getDeclaredField("KEPT");
        kept.setAccessible(true);
        ((Set<?>) kept.get(null)).clear();
    }

    private static final String SWITCH = "jmc.agent.arrayElements";

    private static JmcModelCheckerReport check(
            String strategy, String policy, JmcFunctionalTestTarget.Target program)
            throws Exception {
        return check(strategy, policy, 1L, program);
    }

    private static JmcModelCheckerReport check(
            String strategy, String policy, long seed, JmcFunctionalTestTarget.Target program)
            throws Exception {
        assertNotEquals("true", System.getProperty("jmc.agent.readValues"));
        JmcCheckerConfiguration.Builder builder =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(strategy.equals("trust") ? 1000 : 50)
                        .seed(seed)
                        .reportPath("build/test-results/array-elements");
        if (policy != null) {
            builder.schedulingPolicy(SchedulingPolicy.valueOf(policy));
        }
        return new JmcModelChecker(builder.build())
                .check(new JmcFunctionalTestTarget("array", program));
    }

    @ParameterizedTest
    @CsvSource({
        "int, FIFO", "int, LIFO", "int, RANDOM", "boolean, FIFO", "boolean, LIFO", "byte, FIFO",
        "byte, LIFO", "double, FIFO", "double, LIFO", "String, FIFO", "String, LIFO", "String, RANDOM"
    })
    void trustReadsBothValues(String type, String policy) throws Exception {
        Set<Object> seen = new HashSet<>();
        JmcModelCheckerReport report =
                check("trust", policy, () -> ArrayPrograms.readWhileWritten(type, seen::add));
        assertEquals(2, seen.size(), seen.toString());
        assertEquals(2, report.getTotalIterations() - report.getBlockedIterations());
        assertNull(report.getIncomplete());
    }

    /** The JDK reads the pair in one step and stores the stamp in a later one. */
    @ParameterizedTest
    @ValueSource(strings = {"FIFO", "LIFO", "RANDOM"})
    void theStampIsStoredAfterTheRead(String policy) throws Exception {
        Set<String> seen = new HashSet<>();
        check("trust", policy, () -> ArrayPrograms.stampStoredLate(seen::add));
        // the value main reads in the array, and the last one
        assertEquals(Set.of("0 0", "-1 0", "-1 1", "1 1"), seen);
    }

    @Test
    void twoElementsAreTwoLocations() throws Exception {
        assertEquals(1, check("trust", "FIFO", ArrayPrograms::twoElements).getTotalIterations());
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "random", "pct"})
    void theInstructionsBehaveAsInJava(String strategy) throws Exception {
        assertNull(check(strategy, null, ArrayPrograms::asInJava).getIncomplete());
    }

    /** The library's writes are seen, whatever fills or copies the array. */
    @ParameterizedTest
    @CsvSource({
        "toArray, FIFO, 1", "toArray, LIFO, 1", "toArray, RANDOM, 1", "toArray, RANDOM, 2",
        "toArray, RANDOM, 3", "ownToArray, FIFO, 1", "ownToArray, LIFO, 1", "ownToArray, RANDOM, 3",
        "arraycopy, FIFO, 1", "arraycopy, LIFO, 1", "arraycopy, RANDOM, 3", "fill, FIFO, 1",
        "fill, LIFO, 1", "fill, RANDOM, 3", "setAll, FIFO, 1", "setAll, LIFO, 1", "setAll, RANDOM, 3", "copyOf, FIFO, 1", "copyOf, LIFO, 1", "copyOf, RANDOM, 3"
    })
    void trustFindsTheEmptyArray(String how, String policy, long seed) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "trust",
                                        policy,
                                        seed,
                                        () -> ArrayMethodPrograms.published(how)));
        assertTrue(e.getMessage().contains("empty"), e.getMessage());
    }

    /** Outside a check the methods of the JDK run as they are; in a check they give the same. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    void theMethodsGiveWhatJavaGives(String strategy) throws Exception {
        Map<String, String> java = ArrayMethodPrograms.results();
        List<Map<String, String>> seen = new ArrayList<>();
        JmcModelCheckerReport report =
                check(strategy, null, () -> seen.add(ArrayMethodPrograms.results()));
        assertEquals(java, seen.get(0));
        assertNull(report.getIncomplete());
        assertEquals(strategy.equals("trust") ? 1 : 50, seen.size());
    }

    /** What a library does with an array is not seen; the check names the method. */
    @ParameterizedTest
    @CsvSource({
        "asList, java.util.Arrays.asList", "read, java.io.ByteArrayInputStream",
        "format, java.lang.String.format",
        "reference, java.util.Arrays.asList", "choice, java.util.Arrays.asList",
        "assigned, java.util.Arrays.asList", "deep, java.util.Arrays.deepToString",
        "string reference, java.lang.String", "copy reference, java.lang.System.arraycopy",
        "enum copy, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.copy",
        "enum text, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.text",
        "enum reference, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.reference",
        "enum alias, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.alias",
        "enum choice, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.choice",
        "scala last, scala.jmctest.GenericArrays.first",
        "scala below one, scala.jmctest.GenericArrays.at",
        "scala below a long, scala.jmctest.GenericArrays.at",
        "scala two, scala.jmctest.GenericArrays.any",
        "scala inherited, scala.jmctest.GenericArrays.second",
        "enum scala, scala.jmctest.GenericArrays.at",
        "enum constructor, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Copied.<init>",
        "enum initializer, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Kept.<clinit>",
        "enum, org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.increment"
    })
    void anUnknownMethodMakesTheCheckIncomplete(String how, String method) throws Exception {
        JmcFunctionalTestTarget.Target program = () -> ArrayMethodPrograms.unknown(how);
        assertEquals(
                "array elements not tracked in " + method,
                check("trust", "FIFO", program).getIncomplete());
        assertNull(check("random", null, program).getIncomplete());
    }

    /** These calls are refused, under every strategy. */
    @ParameterizedTest
    @CsvSource({
        "reflection, 'java.lang.reflect.Array.get(Object, int)'",
        "handle, java.lang.invoke.VarHandle.setVolatile"
    })
    void aCallThatReachesAnElementIsRefused(String how, String call) {
        for (String strategy : new String[] {"trust", "random"}) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(strategy, null, () -> ArrayMethodPrograms.unknown(how)));
            assertEquals("not supported: " + call, e.getMessage(), strategy);
        }
    }

    /**
     * Also in a second check. Its initializer is then run again in the check, and what it did in the first
     * check still counts; if the agent manages static initialization, only the check itself does.
     */
    @Test
    @Order(Integer.MAX_VALUE)
    void aLibraryKeepsAnArrayOfAStaticInitializer() throws Exception {
        String note = "array elements not tracked in java.util.Arrays.asList";
        assertEquals(note, check("trust", "FIFO", ArrayMethodPrograms::view).getIncomplete());
        boolean managed = "on".equals(System.getProperty("jmc.managedStatics"));
        assertEquals(
                managed ? note : note + "; " + note + ", called outside a check or in a static initializer",
                check("trust", "FIFO", ArrayMethodPrograms::view).getIncomplete());
    }

    /** The program can call the reference in every later check. */
    @Test
    void aReferenceCountsForLaterChecks() throws Exception {
        check("trust", "FIFO", () -> ArrayMethodPrograms.unknown("copy reference"));
        assertNull(check("trust", "FIFO", ArrayMethodPrograms::known).getIncomplete());
        ArrayMethodPrograms.unknown("copy reference");
        assertEquals(
                "array elements not tracked in java.lang.System.arraycopy, called outside a check"
                        + " or in a static initializer",
                check("trust", "FIFO", ArrayMethodPrograms::known).getIncomplete());
    }

    /** Only the check in which a library copies the elements can miss something. */
    @Test
    void aCopyCountsForItsCheckOnly() throws Exception {
        check("trust", "FIFO", () -> ArrayMethodPrograms.unknown("format"));
        check("trust", "FIFO", () -> ArrayMethodPrograms.unknown("enum constructor"));
        assertNull(check("trust", "FIFO", ArrayMethodPrograms::known).getIncomplete());
    }

    /** No failure that Java does not have. */
    @Test
    void noAccessThatJavaDoesNotMake() throws Exception {
        for (String policy : List.of("FIFO", "LIFO", "RANDOM")) {
            check("trust", policy, ArrayMethodPrograms::equalToItself);
            check("trust", policy, ArrayMethodPrograms::sortsWhatIsSorted);
        }
    }

    @Test
    void aCopyIsMadeInSteps() throws Exception {
        Set<Integer> seen = new HashSet<>();
        check("trust", "FIFO", () -> ArrayMethodPrograms.copyInSteps(seen));
        assertEquals(Set.of(1, 5), seen);
    }

    @Test
    void anArrayMadeForTheCallDoesNotCount() throws Exception {
        assertNull(check("trust", "FIFO", ArrayMethodPrograms::known).getIncomplete());
    }

    /** Switched off: the check says so if the program uses an array, and only then. */
    @Test
    void switchedOff() throws Exception {
        String before = System.getProperty(SWITCH);
        System.setProperty(SWITCH, "false");
        try {
            JmcFunctionalTestTarget.Target array =
                    () -> ArrayPrograms.readWhileWritten("int", value -> {});
            assertEquals(
                    "array elements not tracked", check("trust", "FIFO", array).getIncomplete());
            assertNull(check("trust", "FIFO", ArrayPrograms::aField).getIncomplete());
            assertNull(check("random", null, array).getIncomplete());
        } finally {
            if (before == null) {
                System.clearProperty(SWITCH);
            } else {
                System.setProperty(SWITCH, before);
            }
        }
        assertNull(check("trust", "FIFO", ArrayPrograms::aField).getIncomplete());
    }
}
