package org.mpi_sws.jmc.api.util.concurrent;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** Threads with a method {@code run()} that would replace the one of {@link JmcThread}. */
public class ThreadRunMethodTest {

    /** As the agent writes a class that extends {@code Thread}. */
    public static class Instrumented extends JmcThread {
        public static int runs;

        @Override
        public void run1() {
            runs++;
        }
    }

    /** No class loader of the test finds it. */
    public static class Missing {}

    /** As a class that the agent leaves out. */
    public static class LeftOut extends Instrumented {
        @Override
        public void run() {
            super.run();
            throw new AssertionError("missed");
        }

        public Missing other(Missing missing) {
            return missing;
        }
    }

    /** The same without a method {@code run()}. */
    public static class LeftOutWithoutRun extends Instrumented {
        public Missing other(Missing missing) {
            return missing;
        }
    }

    /** Not public, so the compiler gives {@link WithBridge} a method {@code run()} that calls this one. */
    static class Hidden extends JmcThread {
        @Override
        public void run() {
            super.run();
        }

        @Override
        public void run1() {
            Instrumented.runs++;
        }
    }

    public static class WithBridge extends Hidden {
        public Missing other(Missing missing) {
            return missing;
        }
    }

    /** Defines the given classes itself and does not find {@link Missing}. */
    private static final class WithoutMissing extends ClassLoader {
        private final List<String> own;

        WithoutMissing(Class<?>... own) {
            super(ThreadRunMethodTest.class.getClassLoader());
            this.own = Stream.of(own).map(Class::getName).toList();
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(Missing.class.getName())) {
                throw new ClassNotFoundException(name);
            }
            if (!own.contains(name)) {
                return super.loadClass(name, resolve);
            }
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) {
                return loaded;
            }
            try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                byte[] bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    private static Class<?> withoutMissing(Class<?> type, Class<?>... more) throws Exception {
        Class<?>[] own = Stream.concat(Stream.of(type), Stream.of(more)).toArray(Class<?>[]::new);
        Class<?> loaded = new WithoutMissing(own).loadClass(type.getName());
        assertThrows(NoClassDefFoundError.class, () -> loaded.getDeclaredMethod("run"));
        return loaded;
    }

    private static JmcThread create(Class<?> type) {
        return assertDoesNotThrow(() -> (JmcThread) type.getConstructor().newInstance());
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(5)
                                .seed(1L)
                                .build());
        return assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () -> checker.check(new JmcFunctionalTestTarget("run", program::run)));
    }

    private static void refused(String strategy, Class<?> type, Runnable program) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program));
        assertTrue(
                thrown.getMessage()
                        .startsWith("not supported: a thread with the method run() of " + type.getName()),
                thrown.getMessage());
    }

    @Test
    public void refusedAlsoIfAnotherMethodNamesAMissingClass() throws Exception {
        Class<?> type = withoutMissing(LeftOut.class);
        refused("trust", type, () -> create(type).start());
        refused("random", type, () -> create(type).start());
    }

    @Test
    public void runsIfOnlyAnotherMethodNamesAMissingClass() throws Exception {
        runs(withoutMissing(LeftOutWithoutRun.class));
        runs(withoutMissing(WithBridge.class, Hidden.class));
    }

    private static void runs(Class<?> type) throws Exception {
        Runnable program =
                () -> {
                    Instrumented.runs = 0;
                    JmcThread thread = create(type);
                    thread.start();
                    assertDoesNotThrow(() -> thread.join1());
                    assertEquals(1, Instrumented.runs, "runs");
                };
        check("trust", program);
        check("random", program);
    }

    /** Extends {@link JmcThread} in its source. */
    public static class Direct extends JmcThread {
        @Override
        public void run() {
            throw new AssertionError("missed");
        }
    }

    private static void pool(String call, JmcThread thread) {
        switch (call) {
            case "future" -> new JmcFuture<>(thread);
            case "futureWithResult" -> new JmcFuture<>(thread, 1);
            case "scheduled" -> new JmcScheduledFuture<>(thread, 0, TimeUnit.NANOSECONDS, false);
            case "scheduledWithResult" ->
                    new JmcScheduledFuture<>(thread, 1, 0, TimeUnit.NANOSECONDS, false);
            case "execute" -> new JmcExecutorService(1).execute(thread);
            default -> throw new IllegalArgumentException(call);
        }
    }

    /** A pool would only run {@code run1()}. */
    @Test
    public void aPoolRefusesAnyRunMethod() {
        for (String call :
                List.of("future", "futureWithResult", "scheduled", "scheduledWithResult", "execute")) {
            refused("random", Direct.class, () -> pool(call, new Direct()));
            refused("random", LeftOut.class, () -> pool(call, new LeftOut()));
        }
    }

    /** A pool takes a thread without the method. */
    @Test
    public void aPoolRunsAThreadWithoutTheMethod() throws Exception {
        check(
                "trust",
                () -> {
                    Instrumented.runs = 0;
                    JmcExecutorService pool = new JmcExecutorService(1);
                    JmcFuture<Integer> future = pool.submit(new Instrumented(), 1);
                    assertDoesNotThrow(() -> future.get());
                    pool.shutdown();
                    assertEquals(1, Instrumented.runs, "runs");
                });
    }
}
