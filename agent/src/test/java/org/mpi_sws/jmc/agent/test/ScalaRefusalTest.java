package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * The global execution context and the parallel collections of the Scala library are refused by name
 * during a check, whether or not the agent instruments the library. The strategy does not matter: the
 * refusal comes before any event. The classes are those of {@link ScalaClassFiles}.
 */
class ScalaRefusalTest {

    private static final String GLOBAL = "scala.concurrent.ExecutionContext.global";

    private static final String PARALLEL = "scala.collection.parallel";

    /** The settings in which the library is instrumented, turned off, and excluded. */
    static Stream<String> settings() {
        String program = "instrumentingPackages=com.example";
        return Stream.of(
                program,
                program + ",scalaLibrary=true",
                program + ",scalaLibrary=false",
                program + ",excludedPackages=scala",
                program + ",scalaLibrary=false,excludedPackages=scala",
                "scalaLibrary=true",
                "scalaLibrary=false");
    }

    /** The call is refused before the code of the library runs. */
    private static void refusedInACheck(String construct, Callable<?> call) {
        int before = ScalaClassFiles.count();
        Throwable thrown = ScalaClassFiles.thrownInACheck(call);
        assertNotNull(thrown, "not refused: " + construct);
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getClass(), thrown.toString());
        String message = thrown.getMessage();
        assertTrue(message.startsWith("not supported: "), message);
        assertTrue(message.contains(construct), message);
        assertEquals(before, ScalaClassFiles.count(), "the code of the library has run");
    }

    /** The call is refused in a check, and does what it did before outside of one. */
    private static void refused(String construct, Callable<?> call) throws Exception {
        refusedInACheck(construct, call);
        int before = ScalaClassFiles.count();
        call.call();
        assertEquals(before + 1, ScalaClassFiles.count(), "outside a check");
    }

    @ParameterizedTest
    @MethodSource("settings")
    void globalContext(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object context = library.make(ScalaClassFiles.CONTEXT);
        Method global = context.getClass().getMethod("global");
        refused(GLOBAL, () -> global.invoke(context));
    }

    @ParameterizedTest
    @MethodSource("settings")
    void implicitGlobalContext(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object implicits = library.make(ScalaClassFiles.IMPLICITS);
        Method global = implicits.getClass().getMethod("global");
        refused("Implicits.global", () -> global.invoke(implicits));
    }

    /** It runs a task on the thread that gives it the task, so there is no thread outside JMC. */
    @ParameterizedTest
    @MethodSource("settings")
    void parasiticContextIsNotRefused(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object context = library.make(ScalaClassFiles.CONTEXT);
        Method parasitic = context.getClass().getMethod("parasitic");
        int before = ScalaClassFiles.count();
        assertNull(ScalaClassFiles.thrownInACheck(() -> parasitic.invoke(context)));
        assertEquals(before + 1, ScalaClassFiles.count());
    }

    /** {@code ExecutionContext.fromExecutor(null)} makes such a pool without {@code global}. */
    @ParameterizedTest
    @MethodSource("settings")
    void factoryOfThePool(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Constructor<?> factory = library.type(ScalaClassFiles.FACTORY).getConstructors()[0];
        refused("ExecutionContext.global", () -> factory.newInstance(true, 1, "pool", null));
    }

    /** The pool was made before the check, and is used in it. */
    @ParameterizedTest
    @MethodSource("settings")
    void poolMadeBeforeTheCheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        ForkJoinPool pool = (ForkJoinPool) library.make(ScalaClassFiles.POOL);
        try {
            Executor executor = pool;
            CountDownLatch ran = new CountDownLatch(1);
            Callable<?> use =
                    () -> {
                        executor.execute(ran::countDown);
                        return null;
                    };
            refusedInACheck("ExecutionContext.global", use);
            assertEquals(0, pool.getPoolSize(), "the pool has started a thread");
            assertEquals(1, ran.getCount());
            use.call();
            assertTrue(ran.await(30, TimeUnit.SECONDS), "outside a check the task runs");
        } finally {
            pool.shutdownNow();
        }
    }

    /** The class of the pool declares the method itself. */
    @ParameterizedTest
    @MethodSource("settings")
    void poolWithItsOwnMethod(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        ForkJoinPool pool = (ForkJoinPool) library.make(ScalaClassFiles.POOL_WITH_EXECUTE);
        try {
            Executor executor = pool;
            refused(
                    "ExecutionContext.global",
                    () -> {
                        executor.execute(() -> {});
                        return null;
                    });
        } finally {
            pool.shutdownNow();
        }
    }

    /** Every parallel collection, builder of one, and support for tasks calls one of these. */
    @ParameterizedTest
    @MethodSource("settings")
    void initialisersOfTheParallelCollections(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        for (String name :
                new String[] {
                    ScalaClassFiles.PARALLEL, ScalaClassFiles.COMBINER, ScalaClassFiles.TASKS
                }) {
            Class<?> trait = library.type(name);
            Method init = trait.getMethod("$init$", trait);
            refused(PARALLEL, () -> init.invoke(null, (Object) null));
        }
    }

    /** The collection or the builder was made before the check, and is used in it. */
    @ParameterizedTest
    @MethodSource("settings")
    void parallelCollectionMadeBeforeTheCheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object vector = library.make(ScalaClassFiles.PARALLEL_VECTOR);
        Method support = vector.getClass().getMethod("tasksupport");
        refused(PARALLEL, () -> support.invoke(vector));

        Object combiner = library.make(ScalaClassFiles.VECTOR_COMBINER);
        Method ofCombiner = combiner.getClass().getMethod("combinerTaskSupport");
        refused(PARALLEL, () -> ofCombiner.invoke(combiner));
    }
}
