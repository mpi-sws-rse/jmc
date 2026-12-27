package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * The places in the Scala library where a thread waits. A program can reach them without {@code Await},
 * for example with {@code ready} of a future and null for the permit, or with a process made before
 * the check. They are refused by name if the class that waits is not instrumented. The strategy does
 * not matter: the refusal comes before any event. The classes are those of {@link ScalaClassFiles}.
 */
class ScalaDirectWaitTest {

    private static final String OUTSIDE = " when the Scala library is not instrumented";
    private static final String FUTURE =
            "not supported: a wait for a scala.concurrent.Future" + OUTSIDE;
    private static final String NEVER =
            "not supported: a wait for scala.concurrent.Future.never" + OUTSIDE;
    private static final String PROCESS = "not supported: a wait in scala.sys.process" + OUTSIDE;

    /** The message of the refusal; the code after the wait must not run. */
    private static String refusal(String place, Callable<?> call) {
        int before = ScalaClassFiles.count();
        Throwable thrown = ScalaClassFiles.thrownInACheck(call);
        assertNotNull(thrown, "not refused: " + place);
        assertEquals(
                JmcUnsupportedFeatureException.class, thrown.getClass(), place + ": " + thrown);
        assertEquals(before, ScalaClassFiles.count(), place + ": the thread has waited");
        return thrown.getMessage();
    }

    /** The only method with the name, on a new object. */
    private static Callable<?> call(ScalaClassFiles library, String type, String name)
            throws Exception {
        List<Callable<?>> calls = ScalaClassFiles.calls(library.make(type), name);
        assertEquals(1, calls.size(), type + "." + name);
        return calls.get(0);
    }

    private static void outsideACheck(String place, Callable<?> call, int reached) throws Exception {
        int before = ScalaClassFiles.count();
        // Then the call that parks without a limit returns.
        LockSupport.unpark(Thread.currentThread());
        call.call();
        assertEquals(before + reached, ScalaClassFiles.count(), place + " outside a check");
    }

    private static void futureRefused(ScalaClassFiles library) throws Exception {
        Callable<?> latch = () -> library.make(ScalaClassFiles.LATCH);
        assertEquals(FUTURE, refusal("the latch", latch));
        outsideACheck("the latch", latch, 1);
        for (String name : new String[] {"ready", "result"}) {
            Callable<?> call = call(library, ScalaClassFiles.PROMISE, name);
            assertEquals(FUTURE, refusal(name, call));
            // The latch and the method.
            outsideACheck(name, call, 2);
        }
    }

    private static void futureNotRefused(ScalaClassFiles library) throws Exception {
        for (String name : new String[] {"ready", "result"}) {
            int before = ScalaClassFiles.count();
            Callable<?> call = call(library, ScalaClassFiles.PROMISE, name);
            assertNull(ScalaClassFiles.thrownInACheck(call), name);
            // The promise, the latch and the method.
            assertEquals(before + 3, ScalaClassFiles.count(), name);
        }
    }

    /** One of the methods parks without a limit, the other one with a limit. */
    private static void neverRefused(ScalaClassFiles library) throws Exception {
        for (String name : new String[] {"ready", "result"}) {
            Callable<?> call = call(library, ScalaClassFiles.NEVER, name);
            assertEquals(NEVER, refusal(name, call));
            outsideACheck(name, call, 1);
        }
    }

    /** In instrumented code the call that parks is refused as in a program. */
    private static void neverRefusedAsInAProgram(ScalaClassFiles library) throws Exception {
        for (String name : new String[] {"ready", "result"}) {
            String message = refusal(name, call(library, ScalaClassFiles.NEVER, name));
            assertTrue(message.startsWith("not supported: "), message);
            assertTrue(message.contains("java.util.concurrent.locks.LockSupport.park"), message);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=false,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent."
            })
    void futuresIfTheLibraryIsNotInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        futureRefused(library);
        neverRefused(library);
    }

    /** The future that never ends is not in the package {@code scala.concurrent.impl}. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.impl.",
                "instrumentingPackages=com.example,"
                        + "excludedPackages=scala.concurrent.impl.CompletionLatch"
            })
    void futuresIfOnlyTheLatchIsNotInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        futureRefused(library);
        neverRefusedAsInAProgram(library);
    }

    @Test
    void futuresIfOnlyNeverIsNotInstrumented() throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,"
                                + "excludedPackages=scala.concurrent.Future$never$");
        neverRefused(library);
        futureNotRefused(library);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,scalaLibrary=true",
                "instrumentingPackages=com.example,excludedPackages=scala.collection"
            })
    void futuresIfTheLibraryIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        futureNotRefused(library);
        neverRefusedAsInAProgram(library);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.sys."
            })
    void processesIfTheLibraryIsNotInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Callable<?> join = call(library, ScalaClassFiles.JOINING_PROCESS, "waits");
        assertEquals(PROCESS, refusal(ScalaClassFiles.JOINING_PROCESS, join));
        outsideACheck(ScalaClassFiles.JOINING_PROCESS, join, 1);
        for (String type : ScalaClassFiles.TAKING_PROCESSES) {
            Callable<?> take = call(library, type, "waits");
            assertEquals(PROCESS, refusal(type, take));
            outsideACheck(type, take, 1);
        }
    }

    /** The queue is refused as in a program then, not the process. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent."
            })
    void processesIfTheLibraryIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        for (String type : ScalaClassFiles.TAKING_PROCESSES) {
            String message = refusal(type, call(library, type, "waits"));
            assertTrue(message.startsWith("not supported: "), message);
            assertTrue(message.contains("java.util.concurrent.LinkedBlockingQueue"), message);
        }
    }
}
