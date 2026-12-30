package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code asJavaParStream} of {@code scala.jdk.StreamConverters}: a class of the library makes the
 * parallel stream, whose function runs on threads that JMC does not control.
 *
 * <p>As in {@link ScalaFirstUseTest} there is no Scala library on the class path. The classes are those
 * of {@code src/test/resources/scala-streams}, with the names of the library and its call of {@code
 * StreamSupport}, and each case is a check in a JVM of its own. The JDK divides a list of its own here;
 * these files do not show how a collection of Scala is divided, nor the streams of numbers, for which the
 * library calls other methods of {@code StreamSupport}.
 */
class ScalaParStreamTest {

    private static final String PROGRAM = "instrumentingPackages=com.example";
    private static final String LIBRARY = PROGRAM + ",scalaLibrary=true";
    private static final String ON = ",jmcManagedStatics=on";

    @TempDir static Path classes;

    @BeforeAll
    static void compile() throws Exception {
        ScalaFirstUseTest.compile("src/test/resources/scala-streams", classes);
    }

    private static ChildJvm.Result run(String options, String program, String strategy)
            throws Exception {
        return ScalaFirstUseTest.run(classes, options, program, strategy);
    }

    /** The call that makes the stream is in instrumented code. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void refusedByNameIfTheLibraryIsInstrumented(String strategy) throws Exception {
        for (String options : new String[] {LIBRARY, LIBRARY + ON}) {
            ChildJvm.Result result = run(options, "ParStream", strategy);
            assertEquals(
                    "refused: not supported: java.util.stream.StreamSupport.stream(Spliterator,"
                            + " boolean) for a parallel stream",
                    result.get("OUTCOME"),
                    options + ": " + result.describe());
        }
    }

    /**
     * JMC does not see the call. The first event of the function is refused, on a thread of the pool or
     * on the program's own, whichever comes first; the two have different messages.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void refusedAtTheFirstEventIfTheLibraryIsNotInstrumented(String strategy) throws Exception {
        for (String options : new String[] {PROGRAM, PROGRAM + ON}) {
            ChildJvm.Result result = run(options, "ParStream", strategy);
            String outcome = result.get("OUTCOME");
            assertTrue(
                    outcome.startsWith(
                                    "refused: not supported: code of the program on a thread that JMC"
                                            + " does not control (")
                            || outcome.equals(
                                    "refused: not supported: code of the program in a parallel stream"
                                            + " or another ForkJoinTask"),
                    options + ": " + result.describe());
        }
    }

    /** The same class of the library makes this stream. */
    @ParameterizedTest
    @ValueSource(strings = {PROGRAM, LIBRARY})
    void aStreamThatIsNotParallelPasses(String options) throws Exception {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            ChildJvm.Result result = run(options, "SeqStream", strategy);
            assertEquals("pass", result.get("OUTCOME"), strategy + ": " + result.describe());
        }
    }
}
