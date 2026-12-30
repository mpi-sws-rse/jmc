package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * The places in the Scala library where a thread waits. A program can reach them without {@code Await},
 * for example with {@code ready} of a future and null for the permit, or with a process made before
 * the check. The waits of a future are refused by name if the class that waits is not instrumented,
 * those of a process always. The strategy does not matter: the refusal comes before any event. The
 * classes are those of {@link ScalaClassFiles}.
 */
class ScalaDirectWaitTest {

    private static final String FUTURE = "not supported: a wait for a scala.concurrent.Future when ";
    private static final String NEVER =
            "not supported: a wait for scala.concurrent.Future.never when ";
    private static final String PROCESS = "not supported: a wait in scala.sys.process";

    /** What is not instrumented, as the message names it. */
    private static final String LIBRARY = "the Scala library";

    private static final String LATCH = "scala.concurrent.impl.CompletionLatch";
    private static final String NEVER_ENDS = "scala.concurrent.Future.never";
    private static final String PROMISE = "scala.concurrent.impl.Promise.DefaultPromise";

    /** The message names the wait, and what is not instrumented. */
    private static void names(String wait, String missing, String message) {
        assertEquals(wait + ScalaClassFiles.notInstrumented(missing), message);
    }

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

    private static void futureRefused(ScalaClassFiles library, String missing)
            throws Exception {
        futureRefused(library, missing, missing);
    }

    /** A call is refused before the latch is made, so it can name another class. */
    private static void futureRefused(
            ScalaClassFiles library, String missing, String missingAtTheCall) throws Exception {
        Callable<?> latch = () -> library.make(ScalaClassFiles.LATCH);
        names(FUTURE, missing, refusal("the latch", latch));
        outsideACheck("the latch", latch, 1);
        for (String name : new String[] {"ready", "result"}) {
            Callable<?> call = call(library, ScalaClassFiles.PROMISE, name);
            names(FUTURE, missingAtTheCall, refusal(name, call));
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
    private static void neverRefused(ScalaClassFiles library, String missing)
            throws Exception {
        for (String name : new String[] {"ready", "result"}) {
            Callable<?> call = call(library, ScalaClassFiles.NEVER, name);
            names(NEVER, missing, refusal(name, call));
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
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example;scala.collection.mutable.",
                "instrumentingPackages=com.example,jmcManagedStatics=on",
                "instrumentingPackages=com.example;scala.collection.mutable.,jmcManagedStatics=on",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala,jmcManagedStatics=on",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.",
                "instrumentingPackages=com.example,excludedPackages=scala.collection",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.impl.",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.impl.CompletionLatch",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.Future$never$",
                "instrumentingPackages=com.example,scalaLibrary=false,excludedPackages=scala"
            })
    void futuresIfTheLibraryIsNotInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        futureRefused(library, LIBRARY);
        neverRefused(library, LIBRARY);
    }

    /** The library as a whole is instrumented, so the message names the class that is not. */
    @Test
    void futuresIfTheirPackageIsNotInstrumented() throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,"
                                + "excludedPackages=scala.concurrent.");
        futureRefused(library, LATCH, PROMISE);
        neverRefused(library, NEVER_ENDS);
    }

    /**
     * The future that never ends is not in the package {@code scala.concurrent.impl}. The latch of
     * these files has no superclass of the JDK, so that its own refusal is seen; for the one of Scala
     * see {@link #unfinishedFutureIfOnlyTheLatchOfScalaIsNotInstrumented}.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.impl.",
                "instrumentingPackages=com.example,scalaLibrary=true,"
                        + "excludedPackages=scala.concurrent.impl.CompletionLatch"
            })
    void futuresIfOnlyTheLatchIsNotInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        // The first setting leaves out the class of the promise too.
        futureRefused(library, LATCH, options.endsWith(".impl.") ? PROMISE : LATCH);
        neverRefusedAsInAProgram(library);
    }

    /**
     * The latch of Scala extends a synchroniser of the JDK. The instrumented promise is then refused
     * where it makes the latch, before the constructor. A completed future does not come to that.
     */
    @ParameterizedTest
    @ValueSource(strings = {"", ",jmcManagedStatics=on"})
    void unfinishedFutureIfOnlyTheLatchOfScalaIsNotInstrumented(String more) throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,"
                                + "excludedPackages=scala.concurrent.impl.CompletionLatch"
                                + more);
        library.put(ScalaClassFiles.LATCH, ScalaClassFiles.latchWithItsSuperclass());
        for (String name : new String[] {"ready", "result"}) {
            Callable<?> call = call(library, ScalaClassFiles.PROMISE, name);
            assertEquals(
                    "not supported: new scala.concurrent.impl.CompletionLatch()",
                    refusal(name, call));
            // The latch and the method.
            outsideACheck(name, call, 2);
        }
        Callable<?> latch = () -> library.make(ScalaClassFiles.LATCH);
        names(FUTURE, LATCH, refusal("the latch", latch));
        outsideACheck("the latch", latch, 1);
        for (Map.Entry<String, Callable<?>> call : onACompletedFuture(library).entrySet()) {
            assertNull(ScalaClassFiles.thrownInACheck(call.getValue()), call.getKey());
        }
    }

    /** The class of a promise extends one of the JDK, so an instrumented class cannot make one. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "scala.concurrent.impl.",
                "scala.concurrent.impl.,jmcManagedStatics=on",
                "scala.concurrent.impl.Promise$DefaultPromise"
            })
    void promisesIfTheirClassIsNotInstrumented(String excluded) throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages="
                                + excluded);
        library.put(ScalaClassFiles.PROMISE, ScalaClassFiles.promiseWithItsSuperclass());
        String made = "not supported: new scala.concurrent.impl.Promise$DefaultPromise";
        Callable<?> apply = call(library, ScalaClassFiles.PROMISE_OBJECT, "apply");
        assertEquals(made + "()", refusal("apply", apply));
        Callable<?> successful = call(library, ScalaClassFiles.PROMISE_OBJECT, "successful");
        assertEquals(made + "(Try)", refusal("successful", successful));
        // The promise and the method.
        outsideACheck("apply", apply, 2);
        outsideACheck("successful", successful, 2);
    }

    /** By default a program can make a promise; the README names what a check does not see of it. */
    @ParameterizedTest
    @ValueSource(strings = {"", ",jmcManagedStatics=on"})
    void promisesIfTheLibraryIsNotInstrumented(String more) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles("instrumentingPackages=com.example" + more);
        library.put(ScalaClassFiles.PROMISE, ScalaClassFiles.promiseWithItsSuperclass());
        for (String name : new String[] {"apply", "successful"}) {
            Callable<?> call = call(library, ScalaClassFiles.PROMISE_OBJECT, name);
            int before = ScalaClassFiles.count();
            assertNull(ScalaClassFiles.thrownInACheck(call), name);
            assertEquals(before + 2, ScalaClassFiles.count(), name);
        }
    }

    /** The thread of a shutdown hook is one that JMC does not control if its class is left out. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                ",jmcManagedStatics=on",
                ",scalaLibrary=false",
                ",scalaLibrary=true,excludedPackages=scala.sys."
            })
    void removalOfAShutdownHookIfItsClassIsNotInstrumented(String more) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles("instrumentingPackages=com.example" + more);
        Object caller = library.make(ScalaClassFiles.HOOK_CALLER);
        refusedBefore("not supported: scala.sys.ShutdownHookThread.remove()", caller, "remove");
        Object hook = library.make(ScalaClassFiles.HOOK);
        // The method of the hook and the one that calls it.
        outsideACheck("remove", () -> use(caller, "remove", hook), 2);
    }

    /** The call itself is reached, with null for the thread. */
    @ParameterizedTest
    @ValueSource(strings = {"", ",jmcManagedStatics=on"})
    void removalOfAShutdownHookIfTheLibraryIsInstrumented(String more) throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles("instrumentingPackages=com.example,scalaLibrary=true" + more);
        Object caller = library.make(ScalaClassFiles.HOOK_CALLER);
        Throwable thrown = ScalaClassFiles.thrownInACheck(() -> use(caller, "remove", null));
        assertNotNull(thrown);
        assertEquals(NullPointerException.class, thrown.getClass(), thrown.toString());
    }

    @Test
    void futuresIfOnlyNeverIsNotInstrumented() throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,"
                                + "excludedPackages=scala.concurrent.Future$never$");
        neverRefused(library, NEVER_ENDS);
        futureNotRefused(library);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.collection"
            })
    void futuresIfTheLibraryIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        futureNotRefused(library);
        neverRefusedAsInAProgram(library);
    }

    /** The methods of a promise that is completed already, so that there is no wait. */
    private static Map<String, Callable<?>> onACompletedFuture(ScalaClassFiles library)
            throws Exception {
        Object promise = library.make(ScalaClassFiles.PROMISE);
        Object duration = library.make(ScalaClassFiles.DURATION);
        Map<String, Callable<?>> calls = new TreeMap<>();
        for (Method method : promise.getClass().getMethods()) {
            if (method.getName().equals("ready") || method.getName().equals("result")) {
                calls.put(method.getName(), () -> method.invoke(promise, duration, null));
            }
        }
        assertEquals(List.of("ready", "result"), List.copyOf(calls.keySet()));
        return calls;
    }

    /**
     * Whether the promise is completed at the call depends on a schedule that JMC does not see, so
     * the call is refused in both cases.
     */
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "instrumentingPackages=com.example | the Scala library",
                "instrumentingPackages=com.example;scala.collection.mutable. | the Scala library",
                "instrumentingPackages=com.example,jmcManagedStatics=on | the Scala library",
                "debug=false | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=false | the Scala library",
                "scalaLibrary=false | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala | the Scala library",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent. | scala.concurrent.impl.Promise.DefaultPromise",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent.impl. | scala.concurrent.impl.Promise.DefaultPromise",
                "instrumentingPackages=com.example,scalaLibrary=true,"
                        + "excludedPackages=scala.concurrent.impl.Promise$DefaultPromise"
                        + " | scala.concurrent.impl.Promise.DefaultPromise"
            })
    void completedFutureIfItsClassIsNotInstrumented(String options, String missing)
            throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        for (Map.Entry<String, Callable<?>> call : onACompletedFuture(library).entrySet()) {
            names(FUTURE, missing, refusal(call.getKey(), call.getValue()));
            outsideACheck(call.getKey(), call.getValue(), 1);
        }
    }

    /** The latch is instrumented, but JMC would not see who completes the promise. */
    @Test
    void unfinishedFutureIfOnlyItsClassIsNotInstrumented() throws Exception {
        ScalaClassFiles library =
                new ScalaClassFiles(
                        "instrumentingPackages=com.example,scalaLibrary=true,"
                                + "excludedPackages=scala.concurrent.impl.Promise$DefaultPromise");
        for (String name : new String[] {"ready", "result"}) {
            Callable<?> call = call(library, ScalaClassFiles.PROMISE, name);
            names(FUTURE, PROMISE, refusal(name, call));
            outsideACheck(name, call, 2);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on",
                "instrumentingPackages=scala.concurrent.",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.collection"
            })
    void completedFutureIfTheLibraryIsInstrumented(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        for (Map.Entry<String, Callable<?>> call : onACompletedFuture(library).entrySet()) {
            int before = ScalaClassFiles.count();
            assertNull(ScalaClassFiles.thrownInACheck(call.getValue()), call.getKey());
            assertEquals(before + 1, ScalaClassFiles.count(), call.getKey());
        }
    }

    /** They do not wait; the README names what a check does not see of them. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example;scala.collection.mutable.",
                "instrumentingPackages=com.example,scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,"
                        + "excludedPackages=scala.concurrent.impl.Promise$DefaultPromise"
            })
    void otherMethodsOfAFutureAreNotRefused(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        for (String name : new String[] {"value", "isCompleted", "onComplete"}) {
            Callable<?> call = call(library, ScalaClassFiles.PROMISE, name);
            int before = ScalaClassFiles.count();
            assertNull(ScalaClassFiles.thrownInACheck(call), name);
            assertEquals(before + 1, ScalaClassFiles.count(), name);
        }
    }

    /** Calls the method that makes the call with this name on the thing. */
    private static Object use(Object process, String call, Object thing) throws Exception {
        return process.getClass().getMethod(call, Object.class).invoke(process, thing);
    }

    /** With null the call itself would throw, so a refusal shows that it was not reached. */
    private static void refusedBefore(String message, Object process, String call) {
        String place = process.getClass().getName() + ", " + call;
        assertEquals(message, refusal(place, () -> use(process, call, null)));
    }

    /** With every setting. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.sys.",
                "instrumentingPackages=com.example,excludedPackages=scala.concurrent.",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.sys.",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.concurrent."
            })
    void processes(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object simple = library.make(ScalaClassFiles.SIMPLE_PROCESS);
        refusedBefore(PROCESS, simple, "waitFor");
        refusedBefore(PROCESS, simple, "join");
        outsideACheck("waitFor", () -> use(simple, "waitFor", new EndedProcess()), 1);
        for (String type : ScalaClassFiles.TAKING_PROCESSES) {
            Object taking = library.make(type);
            refusedBefore(PROCESS, taking, "take");
            LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(List.of("an element"));
            outsideACheck(type, () -> use(taking, "take", queue), 1);
            assertEquals(0, queue.size(), type);
        }
    }

    /** With every setting; else the process would be there after the check. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "debug=false",
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,excludedPackages=scala.sys.",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala.sys."
            })
    void startOfAProcess(String options) throws Exception {
        Object starting =
                new ScalaClassFiles(options).make(ScalaClassFiles.STARTING_PROCESS);
        refusedBefore("not supported: the threads of scala.sys.process", starting, "start");

        // Outside a check the call is reached; there is no such command.
        ProcessBuilder builder = new ProcessBuilder("jmc-test-no-such-command");
        InvocationTargetException e =
                assertThrows(
                        InvocationTargetException.class, () -> use(starting, "start", builder));
        assertEquals(IOException.class, e.getCause().getClass());
    }

    /** An instrumented class cannot use the thread that this test makes. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example",
                "instrumentingPackages=com.example,scalaLibrary=false",
                "instrumentingPackages=com.example,excludedPackages=scala",
                "instrumentingPackages=com.example,scalaLibrary=true,excludedPackages=scala"
            })
    void processThatJoinsOutsideACheck(String options) throws Exception {
        Object simple = new ScalaClassFiles(options).make(ScalaClassFiles.SIMPLE_PROCESS);
        // A thread that was not started is not waited for.
        outsideACheck("SimpleProcess", () -> use(simple, "join", new Thread(() -> {})), 1);
    }

    /** A process that has ended; there is none of the operating system. */
    private static final class EndedProcess extends Process {
        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public int waitFor() {
            return 0;
        }

        @Override
        public int exitValue() {
            return 0;
        }

        @Override
        public void destroy() {}
    }
}
