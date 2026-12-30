package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.BiFunction;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * {@code Await.result} and {@code Await.ready} are refused by name if the agent does not instrument
 * the Scala library, since the thread would then wait outside JMC. The wait itself is in the package
 * {@code scala.concurrent.impl}, and for the future that never ends in its own class, so it is enough
 * that one of these is left out. The strategy does not matter: the refusal comes before any event. The
 * classes are those of {@link ScalaClassFiles}.
 */
class ScalaAwaitTest {

    /** The calls of the program, with the method that each one calls. */
    private static Map<String, Callable<?>> calls(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Class<?> caller = library.type(ScalaClassFiles.CALLER);
        Object await = library.make(ScalaClassFiles.AWAIT_OBJECT);
        Map<String, Callable<?>> calls = new LinkedHashMap<>();
        for (String name : new String[] {"result", "ready"}) {
            calls.put(
                    name + " on the object",
                    () ->
                            caller.getMethod(name + "OnObject", await.getClass())
                                    .invoke(null, await));
            calls.put(name + " of the class", () -> caller.getMethod(name + "Static").invoke(null));
            calls.put(name + " by a reference", () -> callReference(caller, name + "Reference"));
        }
        return calls;
    }

    @SuppressWarnings("unchecked")
    private static Object callReference(Class<?> caller, String method) throws Exception {
        return ((BiFunction<Object, Object, Object>) caller.getMethod(method).invoke(null))
                .apply(null, null);
    }

    /** Outside a check each call reaches the library. */
    private static void reachesTheLibrary(String place, Callable<?> call) throws Exception {
        int before = ScalaClassFiles.count();
        call.call();
        assertEquals(before + 1, ScalaClassFiles.count(), place);
    }

    /** The message names the class that is left out, or the library if none of it is instrumented. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "instrumentingPackages=com.example | the Scala library",
                "instrumentingPackages=com.example;scala.collection.mutable. | the Scala library",
                "instrumentingPackages=com.example,jmcManagedStatics=on | the Scala library",
                "instrumentingPackages=com.example;scala.collection.mutable.,jmcManagedStatics=on | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala,jmcManagedStatics=on | the Scala library",
                "debug=false | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=false | the Scala library",
                "scalaLibrary=false | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala. | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala. | the Scala library",
                "instrumentingPackages=scala.concurrent.Await | the Scala library",
                "instrumentingPackages=scala.concurrent.Await,scalaLibrary=false | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=false,excludedPackages=scala | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala.collection | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent. | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.Await | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.impl. | the Scala library",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.Future$never$ | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent. | scala.concurrent.Await",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.Await | scala.concurrent.Await",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.impl."
                        + " | scala.concurrent.impl.CompletionLatch",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.Future$never$"
                        + " | scala.concurrent.Future.never",
                "instrumentingPackages=com.example,scalaLibrary=true,"
                        + "excludedPackages=scala.concurrent.impl.Promise$DefaultPromise"
                        + " | scala.concurrent.impl.Promise.DefaultPromise"
            })
    void refusedIfAWaitIsNotInstrumented(String options, String missing) throws Exception {
        for (Map.Entry<String, Callable<?>> entry : calls(options).entrySet()) {
            String place = entry.getKey();
            int before = ScalaClassFiles.count();
            Throwable thrown = ScalaClassFiles.thrownInACheck(entry.getValue());
            assertNotNull(thrown, "not refused: " + place);
            assertEquals(
                    JmcUnsupportedFeatureException.class,
                    thrown.getClass(),
                    place + ": " + thrown);
            String message = thrown.getMessage();
            String method = place.substring(0, place.indexOf(' '));
            assertEquals(
                    "not supported: scala.concurrent.Await."
                            + method
                            + " when "
                            + ScalaClassFiles.notInstrumented(missing),
                    message);
            assertEquals(before, ScalaClassFiles.count(), place + ": the library was called");
            reachesTheLibrary(place, entry.getValue());
        }
    }

    /** The refusal of the wait itself is left to the code inside the library. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.collection",
                "instrumentingPackages=scala.concurrent",
                "instrumentingPackages=scala.concurrent,scalaLibrary=false"
            })
    void notRefusedAtTheCallIfTheLibraryIsInstrumented(String options) throws Exception {
        for (Map.Entry<String, Callable<?>> entry : calls(options).entrySet()) {
            int before = ScalaClassFiles.count();
            assertNull(ScalaClassFiles.thrownInACheck(entry.getValue()), entry.getKey());
            assertEquals(before + 1, ScalaClassFiles.count(), entry.getKey());
        }
    }
}
