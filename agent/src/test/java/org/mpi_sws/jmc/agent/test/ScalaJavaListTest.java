package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * What only the list for Java refuses in the Scala library if the library is instrumented. No visitor
 * for Scala is involved, so a change of that list could make one of these silent. For {@code TrieMap} see
 * {@link ScalaTrieMapTest#ifItIsInstrumented}. The strategy does not matter, whether random, pct or
 * trust: the refusal comes before any event. The classes are those of {@link ScalaClassFiles}.
 */
class ScalaJavaListTest {

    private static void refused(String java, Callable<?> call) {
        int before = ScalaClassFiles.count();
        Throwable thrown = ScalaClassFiles.thrownInACheck(call);
        assertNotNull(thrown, "not refused: " + java);
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getClass(), thrown.toString());
        assertTrue(thrown.getMessage().startsWith("not supported: "), thrown.getMessage());
        assertTrue(thrown.getMessage().contains(java), thrown.getMessage());
        assertEquals(before, ScalaClassFiles.count(), java + ": the library has gone on");
    }

    private static Callable<?> call(ScalaClassFiles library, String type, String name)
            throws Exception {
        List<Callable<?>> calls = ScalaClassFiles.calls(library.make(type), name);
        assertEquals(1, calls.size(), type + "." + name);
        return calls.get(0);
    }

    /**
     * The exception: the map of all symbols has a lock for reading and writing, but JMC leaves a
     * symbol and this map as they are. So nothing is refused, and the lock is the one of the JDK.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on"
            })
    void symbol(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        PremainInstrumentor agent = new PremainInstrumentor(new AgentArgs(options));
        Map<String, byte[]> files =
                Map.of(
                        "scala/Symbol", ScalaClassFiles.plainClass("scala/Symbol"),
                        "scala/Symbol$", ScalaClassFiles.plainClass("scala/Symbol$"),
                        ScalaClassFiles.UNIQUENESS_CACHE,
                                ScalaClassFiles.classFiles().get(ScalaClassFiles.UNIQUENESS_CACHE));
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            assertArrayEquals(
                    file.getValue(),
                    agent.transform(library, file.getKey(), null, null, file.getValue()),
                    file.getKey());
        }

        int before = ScalaClassFiles.count();
        assertNull(
                ScalaClassFiles.thrownInACheck(
                        () -> library.make(ScalaClassFiles.UNIQUENESS_CACHE)));
        assertEquals(before + 1, ScalaClassFiles.count(), "the cache was not made");

        Object cache = library.make(ScalaClassFiles.UNIQUENESS_CACHE);
        Method lock = cache.getClass().getMethod("lock", Object.class);
        ReentrantReadWriteLock ofTheJdk = new ReentrantReadWriteLock();
        assertNull(
                ScalaClassFiles.thrownInACheck(() -> lock.invoke(cache, ofTheJdk.readLock())));
        assertEquals(before + 3, ScalaClassFiles.count(), "the method has not ended");
        assertEquals(1, ofTheJdk.getReadLockCount());
    }

    /** The latch on which the thread waits is a synchroniser of the JDK. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on"
            })
    void unfinishedFuture(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        library.put(ScalaClassFiles.LATCH, ScalaClassFiles.latchWithItsSuperclass());
        for (String name : new String[] {"ready", "result"}) {
            refused(
                    "java.util.concurrent.locks.AbstractQueuedSynchronizer",
                    call(library, ScalaClassFiles.PROMISE, name));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "instrumentingPackages=com.example,scalaLibrary=true",
                "scalaLibrary=true",
                "instrumentingPackages=com.example,scalaLibrary=true,jmcManagedStatics=on"
            })
    void timedGetOfAVariable(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        library.put(ScalaClassFiles.SYNC_VAR, ScalaClassFiles.variableThatWaits());
        refused("java.lang.Object.wait(long)", call(library, ScalaClassFiles.SYNC_VAR, "get"));
    }
}
