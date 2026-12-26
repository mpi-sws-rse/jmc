package org.mpi_sws.jmc.test.lambdas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.uninstrumented.Library;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Methods of the JDK and of a library that is not instrumented, with a {@code Thread} in their
 * signature: the program calls them, and implements them.
 */
public class LibraryMethodTest {

    private static void same(Object found, Object expected) {
        if (!expected.equals(found)) {
            throw new AssertionError(found + ", expected " + expected);
        }
    }

    private static void runs(Object thread, AtomicInteger count) throws InterruptedException {
        Thread t = (Thread) thread;
        int before = count.get();
        t.start();
        t.join();
        same(count.get(), before + 1);
    }

    private static Thread named(String name) {
        Thread thread = new Thread(() -> {});
        thread.setName(name);
        return thread;
    }

    private static class Factory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable r) {
            return new Thread(r);
        }
    }

    /** The method has a more special result; the compiler adds the one of the interface. */
    private static class Special implements ThreadFactory {
        @Override
        public Own newThread(Runnable r) {
            return new Own(r);
        }
    }

    private static class Own extends Thread {
        Own(Runnable r) {
            super(r);
        }
    }

    /** Declares the method of the library's interface again. */
    private interface Again extends Library.MakesThread {
        @Override
        Thread make(Runnable r);
    }

    private static class Worker extends Library.Worker {
        private int calls;

        @Override
        protected Thread create(Runnable r, long number, Thread parent) {
            same(number, 1L);
            same(parent.getName(), "parent");
            calls++;
            return new Thread(r);
        }

        Object ofTheLibrary() {
            return super.create(() -> {}, 1L, null);
        }
    }

    /** Through the interface, through the class, and by references to both. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void programCallsFactory() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Runnable increment = () -> count.incrementAndGet();
        ThreadFactory factory = new Factory();
        runs(factory.newThread(increment), count);
        runs(new Factory().newThread(increment), count);
        Function<Runnable, Thread> reference = factory::newThread;
        runs(reference.apply(increment), count);
        Function<Runnable, Thread> own = new Factory()::newThread;
        runs(own.apply(increment), count);
        ThreadFactory lambda = r -> new Thread(r);
        runs(lambda.newThread(increment), count);
        ThreadFactory special = new Special();
        runs(special.newThread(increment), count);
    }

    /** The library calls methods of classes and interfaces of the program. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void libraryCallsProgram() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Runnable increment = () -> count.incrementAndGet();
        runs(Library.newThread(new Factory(), increment), count);
        runs(Library.newThread(new Special(), increment), count);
        Again again = r -> new Thread(r);
        runs(Library.make(again, increment), count);
        runs(again.make(increment), count);
        Worker worker = new Worker();
        runs(worker.start(increment, named("parent")), count);
        same(worker.calls, 1);
    }

    /** Parameters, also as an array, need no cast. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void parameters() {
        Thread t = named("x");
        same(Library.Worker.nameOf(t), "x");
        same(Library.Worker.count(t, t), 2);
        Function<Thread, String> name = Library.Worker::nameOf;
        same(name.apply(t), "x");
    }

    /** JMC's class does not extend the JDK's: there is no such call, but the class loads. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void atomicParameter() {
        try {
            Library.Worker.valueOf(new AtomicInteger(1));
        } catch (NoSuchMethodError e) {
            return;
        }
        throw new AssertionError("called");
    }

    /** Lambdas that receive a thread from code that names an Object, and capture other values. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void lambdasThatReceiveAThread() {
        Thread t = named("x");
        List<Object> seen = new ArrayList<>();
        long number = 5;
        Consumer<Thread> consumer = x -> seen.add(x.getName() + number);
        List.of(t).forEach(consumer);
        BiFunction<Long, Thread, String> two = (n, x) -> n + x.getName() + this.word() + number;
        seen.add(two.apply(1L, t));
        Function<Thread, String> receiver = Thread::getName;
        seen.add(receiver.apply(t));
        Function<Thread, Holder> constructor = Holder::new;
        seen.add(constructor.apply(t).name);
        Function<AtomicInteger, Integer> atomic = AtomicInteger::get;
        seen.add(atomic.apply(new AtomicInteger(3)));
        same(seen, List.of("x5", "1xw5", "x", "x", 3));
        same((Object) t instanceof Thread, true);
        same((Object) "" instanceof Thread, false);
        Thread none = (Thread) (Object) null;
        same(none == null, true);
    }

    private String word() {
        return "w";
    }

    private static class Holder {
        private final String name;

        Holder(Thread t) {
            name = t.getName();
        }
    }

    private static final String HERE = "org.mpi_sws.jmc.test.lambdas.LibraryMethodTest";

    private static void inThread(Runnable call) {
        Thread thread = new Thread(call);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void caught(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            // the program goes on
        }
    }

    /** The call ends the check, made by main or by a thread, caught or not. */
    private static void refused(String strategy, String name, Runnable call) {
        List<Runnable> programs =
                List.of(
                        call,
                        () -> caught(call),
                        () -> inThread(call),
                        () -> inThread(() -> caught(call)));
        for (int i = 0; i < programs.size(); i++) {
            Runnable program = programs.get(i);
            JmcCheckerConfiguration.Builder configuration =
                    new JmcCheckerConfiguration.Builder()
                            .numIterations(20)
                            .strategyType(strategy)
                            .seed(1L)
                            .reportPath("build/test-results/library-types");
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    new JmcModelChecker(configuration.build())
                                            .check(
                                                    new JmcFunctionalTestTarget(
                                                            "refusal", program::run)),
                            name + ", program " + i);
            assertEquals("not supported: " + name, e.getMessage(), "program " + i);
        }
    }

    private static void refusedThread(String source, Runnable call) {
        for (String strategy : List.of("trust", "random")) {
            refused(strategy, "a java.lang.Thread that JMC did not make, from " + source, call);
        }
    }

    /** The check ends, also if the program catches the exception or a thread is ended by it. */
    @Test
    public void threadOfTheLibraryAsAResult() {
        refusedThread(
                "java.util.concurrent.ThreadFactory.newThread",
                () -> Library.plainFactory().newThread(() -> {}));
        refusedThread(
                "org.mpi_sws.jmc.uninstrumented.Library$Worker.create",
                () -> new Worker().ofTheLibrary());
    }

    @Test
    public void threadOfTheLibraryAsAnArgument() {
        refusedThread(
                HERE + "$Worker.create", () -> new Worker().start(() -> {}, Library.plainThread()));
        String lambda = "the caller of a lambda in " + HERE + ".";
        Library.TakesThread name = t -> t.getName();
        refusedThread(
                lambda + "threadOfTheLibraryAsAnArgument",
                () -> Library.of(name, Library.plainThread()));
        Thread.UncaughtExceptionHandler handler = (t, e) -> t.getName();
        refusedThread(
                lambda + "threadOfTheLibraryAsAnArgument",
                () -> Library.handle(handler, Library.plainThread()));
        Consumer<Thread> consumer = t -> t.getName();
        refusedThread(
                lambda + "threadOfTheLibraryAsAnArgument",
                () -> Library.accept(consumer, Library.plainThread()));
    }

    private static Thread cast(Object o) {
        return (Thread) o;
    }

    private static boolean isThread(Object o) {
        return o instanceof Thread;
    }

    @Test
    public void threadOfTheLibraryInACast() {
        refusedThread("a cast in " + HERE + ".cast", () -> cast(Library.plainThread()));
        refusedThread("a cast in " + HERE + ".isThread", () -> isThread(Library.plainThread()));
    }

    @Test
    public void atomicOfTheLibrary() {
        Library.TakesAtomic f = i -> i.get();
        refused(
                "random",
                "a java.util.concurrent.atomic.AtomicInteger that JMC did not make, from the caller of"
                        + " a lambda in " + HERE + ".atomicOfTheLibrary",
                () -> Library.passAtomic(f));
    }
}
