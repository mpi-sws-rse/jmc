package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * The global execution context and the parallel collections of the Scala library, and the Java futures
 * that it makes from its own, are refused by name during a check, whether or not the agent instruments
 * the library. The strategy does not matter: the refusal comes before any event. The classes are those
 * of {@link ScalaClassFiles}.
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
                program + ",scalaLibrary=true,excludedPackages=scala",
                program + ",scalaLibrary=false,excludedPackages=scala",
                program + ",excludedPackages=scala.concurrent.impl.",
                program + ",scalaLibrary=true,excludedPackages=scala.concurrent.impl.",
                "debug=false",
                program + ";scala.collection.mutable.",
                program + ";scala.collection.mutable.,jmcManagedStatics=on",
                program + ",jmcManagedStatics=on",
                program + ",scalaLibrary=true,jmcManagedStatics=on",
                program + ",scalaLibrary=true,excludedPackages=scala,jmcManagedStatics=on",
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

    /** The factory uses the pool's own thread as a Thread, which has to work outside a check. */
    @ParameterizedTest
    @MethodSource("settings")
    void factoryOfThePoolOutsideACheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Constructor<?> constructor = library.type(ScalaClassFiles.FACTORY).getConstructors()[0];
        ForkJoinPool pool =
                new ForkJoinPool(
                        1,
                        (ForkJoinPool.ForkJoinWorkerThreadFactory)
                                constructor.newInstance(true, 1, "pool", null),
                        null,
                        false);
        try {
            Callable<String> task = () -> Thread.currentThread().getName();
            assertEquals("wired", pool.submit(task).get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** The pool gives the thread and the exception to the handler, which takes the thread as a Thread. */
    @ParameterizedTest
    @MethodSource("settings")
    void taskThatThrowsOutsideACheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object pools = library.make(ScalaClassFiles.POOLS_OBJECT);
        CompletableFuture<Object> reported = new CompletableFuture<>();
        Consumer<Object> reporter = reported::complete;
        Thread.UncaughtExceptionHandler handler =
                (Thread.UncaughtExceptionHandler)
                        pools.getClass()
                                .getMethod("handler", Consumer.class)
                                .invoke(pools, reporter);
        Constructor<?> factory = library.type(ScalaClassFiles.FACTORY).getConstructors()[0];
        ForkJoinPool pool =
                new ForkJoinPool(
                        1,
                        (ForkJoinPool.ForkJoinWorkerThreadFactory)
                                factory.newInstance(true, 1, "pool", handler),
                        handler,
                        false);
        try {
            RuntimeException boom = new RuntimeException("boom");
            Runnable task =
                    () -> {
                        throw boom;
                    };
            pool.execute(task);
            assertSame(boom, reported.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    /** It waits for the garbage collector; {@code poll} does not. */
    @ParameterizedTest
    @MethodSource("settings")
    void referenceQueue(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object queue = library.make(ScalaClassFiles.REFERENCE_QUEUE);
        refusedEach("scala.ref.ReferenceQueue.remove", queue, "remove", 2);
        Callable<?> poll = ScalaClassFiles.calls(queue, "poll").get(0);
        int before = ScalaClassFiles.count();
        assertNull(ScalaClassFiles.thrownInACheck(poll));
        poll.call();
        assertEquals(before + 2, ScalaClassFiles.count());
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

    /** The other methods that give work to the pool; it inherits them from classes of the JDK. */
    @ParameterizedTest
    @MethodSource("settings")
    void otherWaysToUseThePool(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        ForkJoinPool pool = (ForkJoinPool) library.make(ScalaClassFiles.POOL);
        AtomicInteger ran = new AtomicInteger();
        Runnable run = ran::incrementAndGet;
        Callable<Integer> call = ran::incrementAndGet;
        ExecutorService service = pool;
        Map<String, Callable<?>> uses = new LinkedHashMap<>();
        uses.put(
                "execute(ForkJoinTask)",
                () -> {
                    ForkJoinTask<?> task = ForkJoinTask.adapt(run);
                    pool.execute(task);
                    return task.join();
                });
        uses.put("submit(ForkJoinTask)", () -> pool.submit(ForkJoinTask.adapt(run)).get());
        uses.put("submit(Runnable)", () -> pool.submit(run).get());
        uses.put("submit(Runnable) of the interface", () -> service.submit(run).get());
        uses.put("submit(Runnable, T)", () -> pool.submit(run, 1).get());
        uses.put("submit(Callable)", () -> pool.submit(call).get());
        uses.put("invoke(ForkJoinTask)", () -> pool.invoke(ForkJoinTask.adapt(call)));
        uses.put("invokeAll", () -> pool.invokeAll(List.of(call)));
        uses.put("invokeAll with a time", () -> pool.invokeAll(List.of(call), 30, TimeUnit.SECONDS));
        uses.put("invokeAny", () -> pool.invokeAny(List.of(call)));
        uses.put("invokeAny with a time", () -> pool.invokeAny(List.of(call), 30, TimeUnit.SECONDS));
        try {
            for (Map.Entry<String, Callable<?>> use : uses.entrySet()) {
                refusedInACheck("ExecutionContext.global", use.getValue());
                assertEquals(0, pool.getPoolSize(), use.getKey() + " has started a thread");
            }
            assertEquals(0, ran.get());
            int expected = 0;
            for (Map.Entry<String, Callable<?>> use : uses.entrySet()) {
                use.getValue().call();
                expected++;
                assertEquals(expected, ran.get(), use.getKey() + " outside a check");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** The pool of the parallel collections, which a program can also ask for itself. */
    @ParameterizedTest
    @MethodSource("settings")
    void defaultPoolOfTheParallelCollections(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object tasks = library.make(ScalaClassFiles.FORK_JOIN_TASKS_OBJECT);
        Method pool = tasks.getClass().getMethod("defaultForkJoinPool");
        refused("defaultForkJoinPool", () -> pool.invoke(tasks));
    }

    /** The other pool of the parallel collections. */
    @ParameterizedTest
    @MethodSource("settings")
    void defaultThreadPoolOfTheParallelCollections(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object tasks = library.make(ScalaClassFiles.THREAD_POOL_TASKS_OBJECT);
        Method pool = tasks.getClass().getMethod("defaultThreadPool");
        refused("defaultThreadPool", () -> pool.invoke(tasks));
    }

    /** The tasks of an execution context, made before the check and given a task in it. */
    @ParameterizedTest
    @MethodSource("settings")
    void futureTasksMadeBeforeTheCheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object tasks = library.makeWithArguments(ScalaClassFiles.FUTURE_TASKS);
        for (String name : new String[] {"execute", "executeAndWaitResult"}) {
            refusedEach(PARALLEL, tasks, name, 1);
        }
    }

    /** A support for tasks that was made before the check, and is given a task in it. */
    @ParameterizedTest
    @MethodSource("settings")
    void taskSupportMadeBeforeTheCheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object support = library.make(ScalaClassFiles.FORK_JOIN_TASK_SUPPORT);
        for (String name : new String[] {"execute", "executeAndWaitResult"}) {
            refusedEach(PARALLEL, support, name, 1);
        }
    }

    /** {@code asJava} makes a future whose methods use the common pool of the JDK. */
    @ParameterizedTest
    @MethodSource("settings")
    void javaFutureOfAScalaFuture(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        refused(
                "FutureConverters",
                () -> library.makeWithArguments(ScalaClassFiles.JAVA_FUTURE));
    }

    /** The future was made before the check, and is used in it. */
    @ParameterizedTest
    @MethodSource("settings")
    void javaFutureMadeBeforeTheCheck(String options) throws Exception {
        ScalaClassFiles library = new ScalaClassFiles(options);
        Object future = library.makeWithArguments(ScalaClassFiles.JAVA_FUTURE);
        for (String name : ScalaClassFiles.JAVA_FUTURE_METHODS.keySet()) {
            refusedEach("FutureConverters", future, name, 1);
        }
        refusedEach("FutureConverters", future, "get", 2);
    }

    /** Every method with the name is refused, and there are {@code count} of them. */
    private static void refusedEach(String construct, Object object, String name, int count)
            throws Exception {
        List<Callable<?>> calls = ScalaClassFiles.calls(object, name);
        assertEquals(count, calls.size(), name);
        for (Callable<?> call : calls) {
            refused(construct, call);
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
