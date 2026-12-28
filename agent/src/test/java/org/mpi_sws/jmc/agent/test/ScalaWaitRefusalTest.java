package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * The waits of the Scala library that JMC sees only if the agent instruments the library. They are
 * refused by name if it does not, and left alone if it does. The threads of {@code scala.sys.process}
 * are always refused. The strategy does not matter: the refusal comes before any event. The classes
 * are those of {@link ScalaClassFiles}.
 */
class ScalaWaitRefusalTest {

    /** Every call is refused before the library's code runs, and goes through outside a check. */
    private static void refused(String construct, List<Callable<?>> calls) throws Exception {
        assertFalse(calls.isEmpty(), construct);
        for (Callable<?> call : calls) {
            int before = ScalaClassFiles.count();
            Throwable thrown = ScalaClassFiles.thrownInACheck(call);
            assertNotNull(thrown, "not refused: " + construct);
            assertEquals(JmcUnsupportedFeatureException.class, thrown.getClass(), thrown.toString());
            String message = thrown.getMessage();
            assertTrue(message.startsWith("not supported: "), message);
            assertTrue(message.contains(construct), message);
            assertEquals(before, ScalaClassFiles.count(), construct + ": the library was called");
            call.call();
            assertEquals(before + 1, ScalaClassFiles.count(), construct + " outside a check");
        }
    }

    /** Every call reaches the library's code during a check. */
    private static void notRefused(String construct, List<Callable<?>> calls) {
        assertFalse(calls.isEmpty(), construct);
        for (Callable<?> call : calls) {
            int before = ScalaClassFiles.count();
            assertNull(ScalaClassFiles.thrownInACheck(call), construct);
            assertEquals(before + 1, ScalaClassFiles.count(), construct);
        }
    }

    /** What to expect of the calls. */
    private interface Expectation {
        void of(String construct, List<Callable<?>> calls) throws Exception;
    }

    /** Refused, and the message names the library, or else the class of the method. */
    private static Expectation refused(boolean wholeLibrary) {
        return (construct, calls) -> {
            refused(construct, calls);
            String missing =
                    wholeLibrary
                            ? "the Scala library"
                            : construct.substring(0, construct.lastIndexOf('.'));
            for (Callable<?> call : calls) {
                assertEquals(
                        "not supported: "
                                + construct
                                + " when "
                                + ScalaClassFiles.notInstrumented(missing),
                        ScalaClassFiles.thrownInACheck(call).getMessage());
            }
        };
    }

    private static void waits(ScalaClassFiles library, Expectation expected) throws Exception {
        Object variable = library.make(ScalaClassFiles.SYNC_VAR);
        // With and without a time.
        assertEquals(2, ScalaClassFiles.calls(variable, "get").size());
        assertEquals(2, ScalaClassFiles.calls(variable, "take").size());
        for (String name : new String[] {"get", "take", "put"}) {
            expected.of("scala.concurrent.SyncVar." + name, ScalaClassFiles.calls(variable, name));
        }
        Object channel = library.make(ScalaClassFiles.CHANNEL);
        expected.of("scala.concurrent.Channel.read", ScalaClassFiles.calls(channel, "read"));
        Object sync = library.make(ScalaClassFiles.SYNC_CHANNEL);
        for (String name : new String[] {"read", "write"}) {
            expected.of("scala.concurrent.SyncChannel." + name, ScalaClassFiles.calls(sync, name));
        }
    }

    /** The threads of a process are refused with every setting. */
    private static void processes(ScalaClassFiles library) throws Exception {
        for (String name :
                new String[] {ScalaClassFiles.SPAWNED_THREAD, ScalaClassFiles.PIPE_THREAD}) {
            Callable<?> make = () -> library.makeWithArguments(name);
            refused("the threads of scala.sys.process", List.of(make));
            assertEquals(
                    "not supported: the threads of scala.sys.process",
                    ScalaClassFiles.thrownInACheck(make).getMessage());
        }
    }

    /** Neither method waits. */
    private static void othersAreNotRefused(ScalaClassFiles library) throws Exception {
        notRefused(
                "Channel.write",
                ScalaClassFiles.calls(library.make(ScalaClassFiles.CHANNEL), "write"));
        notRefused(
                "SyncVar.unset",
                ScalaClassFiles.calls(library.make(ScalaClassFiles.SYNC_VAR), "unset"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example;scala.collection.mutable.",
                "instrumentingPackages=com.example,jmcManagedStatics=on",
                "instrumentingPackages=com.example;scala.collection.mutable.,jmcManagedStatics=on",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala,jmcManagedStatics=on",
                "debug=false",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.impl.",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.",
                "instrumentingPackages=scala.,scalaLibrary=false",
                "instrumentingPackages=scala.concurrent.mytest",
                "instrumentingPackages=com.example,scalaLibrary=false,excludedPackages=scala",
                "instrumentingPackages=scala,scalaLibrary=false",
                "instrumentingPackages=scala.concurrent.mytest,scalaLibrary=false"
            })
    void refusedIfTheLibraryIsNotInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        waits(library, refused(true));
        processes(library);
        othersAreNotRefused(library);
    }

    /** The classes are not in the package {@code scala.concurrent.impl}. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.impl."
            })
    void notRefusedIfTheLibraryIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        waits(library, ScalaWaitRefusalTest::notRefused);
        processes(library);
        othersAreNotRefused(library);
    }

    /** What counts is whether the class with the wait is instrumented. */
    @Test
    void aPartOfTheLibrary() throws Exception {
        for (String options :
                new String[] {
                    "instrumentingPackages=scala.concurrent",
                    "instrumentingPackages=scala.concurrent,scalaLibrary=false"
                }) {
            ScalaClassFiles concurrentOnly = new ScalaClassFiles(options);
            waits(concurrentOnly, ScalaWaitRefusalTest::notRefused);
            processes(concurrentOnly);
        }

        ScalaClassFiles withoutConcurrent =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,"
                                + "excludedPackages=scala.concurrent.");
        waits(withoutConcurrent, refused(false));
        processes(withoutConcurrent);

        ScalaClassFiles withoutTheClasses =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,"
                                + "excludedPackages=scala.concurrent.SyncVar;"
                                + "scala.concurrent.Channel;scala.concurrent.SyncChannel");
        waits(withoutTheClasses, refused(false));
    }
}
