package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.test.ScalaFirstUseScenario;

/**
 * {@code println} in a set-up and in the program. The Scala library keeps the output in a static field,
 * in an object that can change. If the library is instrumented, every execution sets that field again, and
 * JMC refuses a check whose set-up has read it.
 *
 * <p>As in {@link ScalaFirstUseTest} there is no Scala library on the class path. The classes are those
 * of {@code src/test/resources/scala-console}, with the names of the library, and each case is a check in
 * a JVM of its own. The real {@code Predef$} uses many more objects in its initializer; these files do not
 * show what that does.
 */
class ScalaConsoleTest {

    private static final String PROGRAM = "instrumentingPackages=com.example";
    private static final String LIBRARY = PROGRAM + ",scalaLibrary=true";
    private static final String ON = ",jmcManagedStatics=on";

    @TempDir static Path classes;

    @BeforeAll
    static void compile() throws Exception {
        ScalaFirstUseTest.compile("src/test/resources/scala-console", classes);
    }

    private static ChildJvm.Result run(String options, String program, String strategy)
            throws Exception {
        return ScalaFirstUseTest.run(classes, options, program, strategy);
    }

    /** The program is refused at the read of the field, so it does not print. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void refusedIfTheLibraryIsInstrumented(String strategy) throws Exception {
        ChildJvm.Result result = run(LIBRARY, "PrintsInBoth", strategy);
        assertEquals(
                "refused: not supported: the static field scala.Console$.outVar, which instrumented"
                        + " code outside a check has read: every execution sets it again; move that"
                        + " code into the check (a set-up, or an assertion after an earlier check)",
                result.get("OUTCOME"),
                result.describe());
        assertEquals("printed", result.get("SET_UP"), result.describe());
        assertNull(result.get("PROGRAM"), result.describe());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void passesIfTheLibraryIsNotInstrumented(String strategy) throws Exception {
        for (String options : new String[] {PROGRAM, PROGRAM + ",scalaLibrary=false", PROGRAM + ON}) {
            ChildJvm.Result result = run(options, "PrintsInBoth", strategy);
            assertEquals("pass", result.get("OUTCOME"), options + ": " + result.describe());
            assertEquals("printed", result.get("SET_UP"), options + ": " + result.describe());
            assertEquals("printed", result.get("PROGRAM"), options + ": " + result.describe());
        }
    }

    /** Only the two reads together are refused. */
    @ParameterizedTest
    @ValueSource(strings = {"PrintsInTheSetUp", "PrintsInTheProgram"})
    void passesIfOnlyOneOfThemPrints(String program) throws Exception {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            ChildJvm.Result result = run(LIBRARY, program, strategy);
            assertEquals("pass", result.get("OUTCOME"), strategy + ": " + result.describe());
            String printed = program.equals("PrintsInTheSetUp") ? "SET_UP" : "PROGRAM";
            assertEquals("printed", result.get(printed), strategy + ": " + result.describe());
        }
    }

    /** With the initializers at first use the set-up itself is refused, before there is a check. */
    @Test
    void theSetUpIsRefusedIfTheLibraryIsInstrumentedWithFirstUse() throws Exception {
        ChildJvm.Result result =
                ChildJvm.run(
                        List.of(),
                        List.of(),
                        ScalaFirstUseScenario.class.getName(),
                        List.of(classes.toString(), LIBRARY + ON, "PrintsInBoth", "random"),
                        120);
        assertFalse(result.timedOut, result.describe());
        assertTrue(
                result.output.contains(
                        "not supported: class scala.Predef$ has a static initializer and is used"
                                + " outside a check"),
                result.describe());
        assertNull(result.get("SET_UP"), result.describe());
        assertNull(result.get("OUTCOME"), result.describe());
    }
}
