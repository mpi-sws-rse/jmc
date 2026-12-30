package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Calls of the Scala library whose arrays, method handles or static fields need care: what a check
 * says at its end. As in {@link ScalaFirstUseTest} there is no Scala library on the class path. The
 * classes are those of {@code src/test/resources/scala-library-calls}, with the names of the library
 * and the same calls of the JDK, and each case is a check in a JVM of its own.
 */
class ScalaLibraryCallsTest {

    private static final String PROGRAM = "instrumentingPackages=com.example";
    private static final String LIBRARY = PROGRAM + ",scalaLibrary=true";
    private static final String ON = ",jmcManagedStatics=on";

    private static final String NOT_TRACKED = "array elements not tracked in ";
    private static final String FORMAT = NOT_TRACKED + "java.lang.String.format";
    private static final String AS_LIST = NOT_TRACKED + "java.util.Arrays.asList";

    @TempDir static Path classes;

    @BeforeAll
    static void compile() throws Exception {
        ScalaFirstUseTest.compile("src/test/resources/scala-library-calls", classes);
    }

    private static ChildJvm.Result run(String options, String program, String strategy)
            throws Exception {
        return ScalaFirstUseTest.run(classes, options, program, strategy);
    }

    private static void passes(String options, String program, String strategy, String incomplete)
            throws Exception {
        ChildJvm.Result result = run(options, program, strategy);
        assertEquals("pass", result.get("OUTCOME"), result.describe());
        assertEquals(
                String.valueOf(incomplete), result.get("INCOMPLETE"), result.describe());
    }

    /**
     * What trust says that it has not seen. In {@code format} and {@code formatLocal} of the library
     * nobody else has the array that {@code String.format} gets. A mark for another call stays.
     */
    static Stream<Arguments> marks() {
        return Stream.of(
                        Arguments.of("Format", null),
                        Arguments.of("FormatLocal", null),
                        Arguments.of("FormatThenAnotherCall", AS_LIST),
                        Arguments.of("AnotherCallThenFormat", AS_LIST),
                        Arguments.of("FormatInTheProgram", FORMAT),
                        Arguments.of("FormatInBoth", FORMAT),
                        Arguments.of("SameNameInTheProgram", FORMAT),
                        Arguments.of("JoinInTheMethod", NOT_TRACKED + "java.lang.String.join"),
                        Arguments.of(
                                "FormatterInTheMethod", NOT_TRACKED + "java.util.Formatter.format"),
                        Arguments.of("FormatInAnotherMethod", FORMAT),
                        Arguments.of("FormatInAnotherClass", FORMAT))
                .flatMap(
                        row ->
                                Stream.of("", ON)
                                        .map(more -> Arguments.of(row.get()[0], more, row.get()[1])));
    }

    @ParameterizedTest
    @MethodSource("marks")
    void whatTrustHasNotSeen(String program, String more, String incomplete) throws Exception {
        passes(LIBRARY + more, program, "trust", incomplete);
    }

    /**
     * The sequence of the library holds the program's array. {@code map} reads each element once, in
     * instrumented code, and {@code String.format} gets a copy. Of all accesses only the read of the
     * second element and the write of the other thread are not ordered. The read takes the value from
     * before or the one of the other thread, so there are two executions, and nothing is missed. This
     * holds if JMC runs an initializer at the first use of its class in each execution.
     */
    @Test
    void trustReadsBothValuesOfAFormattedArray() throws Exception {
        ChildJvm.Result result = run(LIBRARY + ON, "FormatWhileWritten", "trust");
        assertEquals("pass", result.get("OUTCOME"), result.describe());
        assertEquals("2", result.get("EXECUTIONS"), result.describe());
        assertEquals("true", result.get("SEEN_1"), result.describe());
        assertEquals("true", result.get("SEEN_2"), result.describe());
        assertEquals("null", result.get("INCOMPLETE"), result.describe());
    }

    /**
     * The same program with the default for static initializers is refused, although it is right. The
     * first execution runs the initializer of {@code ArraySeq$} where the program first uses the
     * class. Before the next one JMC runs it again at the start, so the program's thread has other
     * events in another order. Trust sees that the execution is not the one that it ran before, and
     * gives no result. The README names this limit. A program with one execution is not affected.
     */
    @Test
    void trustGivesNoResultOnAFormattedArrayWithDefaultStatics() throws Exception {
        ChildJvm.Result result = run(LIBRARY, "FormatWhileWritten", "trust");
        String outcome = result.get("OUTCOME");
        assertTrue(outcome.startsWith("refused: "), result.describe());
        assertTrue(
                outcome.contains("This is no result about the program"), result.describe());
        assertTrue(
                outcome.contains("the static field scala.collection.immutable.ArraySeq$.MODULE$"),
                result.describe());
    }

    /**
     * The same race, in a program that expects the value from before: the check ends with the failure
     * of an execution that reads the other thread's value. It ends at the first failure, so this does
     * not say how many executions there are.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", ON})
    void trustFindsTheRaceOnAFormattedArray(String more) throws Exception {
        ChildJvm.Result result = run(LIBRARY + more, "FormatRacy", "trust");
        String outcome = result.get("OUTCOME");
        assertTrue(
                outcome.startsWith("fail:") && outcome.contains("expected 1, found 2"),
                result.describe());
        assertNull(result.get("INCOMPLETE"), result.describe());
    }

    /**
     * A known limit, described in the README, and not what a check should do: the sequence is a class
     * of the program that gives the array itself to {@code String.format}. The JDK reads it unseen, so
     * trust runs one execution and not two, and does not say that it is incomplete. If JMC no longer
     * has this limit, a mark for {@code String.format} or a second execution is right.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", ON})
    void knownLimitNoMarkIfASeqOfTheProgramSharesItsArrayWithFormat(String more) throws Exception {
        ChildJvm.Result result = run(LIBRARY + more, "FormatOfASharingSeq", "trust");
        assertEquals("pass", result.get("OUTCOME"), result.describe());
        assertEquals("null", result.get("INCOMPLETE"), result.describe());
        assertEquals("1", result.get("EXECUTIONS"), result.describe());
    }

    /** The JDK reads the function by a call of the program's class, which asks the library for it. */
    @ParameterizedTest
    @CsvSource({
        "Deserialize, random", "Deserialize, pct", "Deserialize, trust",
        "DeserializeWithAValue, random", "DeserializeWithAValue, pct", "DeserializeWithAValue, trust"
    })
    void deserializationOfAFunctionIsRefused(String program, String strategy) throws Exception {
        for (String more : new String[] {"", ON}) {
            ChildJvm.Result result = run(LIBRARY + more, program, strategy);
            String outcome = result.get("OUTCOME");
            assertTrue(
                    outcome.startsWith(
                            "refused: not supported: java.lang.invoke.MethodHandle.invoke"),
                    more + ": " + result.describe());
        }
    }

    /** The handle is then used in a class that JMC leaves as it is. */
    @ParameterizedTest
    @ValueSource(strings = {"Deserialize", "DeserializeWithAValue"})
    void deserializationWithoutTheLibraryIsNotRefused(String program) throws Exception {
        for (String options : new String[] {PROGRAM, PROGRAM + ON}) {
            ChildJvm.Result result = run(options, program, "random");
            assertEquals("pass", result.get("OUTCOME"), options + ": " + result.describe());
        }
    }

    /** A class of the program outside the packages reads an object of the instrumented library. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aReaderOutsideThePackagesIsRefused(String strategy) throws Exception {
        ChildJvm.Result result = run(LIBRARY + ON, "ReaderOutside", strategy);
        assertEquals(
                "refused: not supported: class org.other.Reader, which is outside the"
                        + " instrumented packages, uses the static field"
                        + " scala.math.package$.MODULE$, which is initialized at its first use in"
                        + " instrumented code only; have class org.other.Reader instrumented too"
                        + " (instrumentingPackages, and not in excludedPackages)",
                result.get("OUTCOME"),
                result.describe());
    }

    /** The JVM initializes the object at the read if JMC does not manage its initializer. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                PROGRAM,
                PROGRAM + ON,
                LIBRARY,
                LIBRARY + ",excludedPackages=scala." + ON
            })
    void aReaderOutsideThePackagesOfAnObjectThatIsNotManaged(String options) throws Exception {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            ChildJvm.Result result = run(options, "ReaderOutside", strategy);
            assertEquals("pass", result.get("OUTCOME"), strategy + ": " + result.describe());
        }
    }
}
