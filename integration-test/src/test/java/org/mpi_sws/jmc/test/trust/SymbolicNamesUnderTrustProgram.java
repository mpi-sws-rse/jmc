package org.mpi_sws.jmc.test.trust;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;

/**
 * The programs of {@link SymbolicNamesUnderTrustTest} (instrumented: their threads and field
 * accesses are rewritten by the agent). In each, one thread creates a symbolic integer u and
 * evaluates a predicate on it, and another thread writes {@code x = 1}. The evaluating thread then
 * evaluates the same predicate again; in the programs that say so, only if the first result is
 * true. No thread changes u.
 *
 * <p>A {@link Holder} holds what the threads computed. JMC does not see it, so its use is no event.
 */
public class SymbolicNamesUnderTrustProgram {

    /** The value with which u is compared. */
    private static final int COMPARED = 42;

    /** The shared location, initially 0. */
    static final class Cell {
        /** The field that one thread writes and another one reads. */
        int x;
    }

    /** Holds a value of the test; not instrumented. */
    @JmcIgnoreInstrumentation
    static final class Holder<T> {
        private volatile T value;

        T get() {
            return value;
        }

        void set(T value) {
            this.value = value;
        }
    }

    /** Whether main has asserted that T has stored a result, and the assertion did not hold. */
    final Holder<Boolean> assertedWithoutAResult = new Holder<>();

    /**
     * What one execution computed.
     *
     * @param before the result of the first evaluation
     * @param read the value read from {@code x}, or -1 if it is not read
     * @param after the result of the second evaluation
     * @param variable the name of the solver variable of u, which ends with the id of the task that
     *     creates u
     */
    @JmcIgnoreInstrumentation
    public record Execution(boolean before, int read, boolean after, String variable) {
        /** The three results, without the name of the variable. */
        String outcome() {
            return "before=" + before + " read=" + read + " after=" + after;
        }
    }

    /** Waits for the end of a thread. */
    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Evaluates {@code u == 42}: one symbolic event, whose result the checker chooses. */
    private static boolean isCompared(SymbolicInteger u) {
        return new SymbolicFormula().evaluate(new ArithmeticFormula().eq(u, COMPARED));
    }

    /**
     * The body of T: evaluates {@code u == 42}, reads {@code x}, and evaluates it again.
     *
     * @param c the shared location
     * @param name the name of the symbolic integer
     * @param result where T stores its execution
     * @return the body
     */
    private static Runnable evaluateReadEvaluate(Cell c, String name, Holder<Execution> result) {
        return () -> {
            SymbolicInteger u = new SymbolicInteger(name);
            boolean before = isCompared(u);
            int read = c.x;
            boolean after = isCompared(u);
            result.set(new Execution(before, read, after, u.getName()));
        };
    }

    /**
     * R constructs an idle thread T2 just before it writes {@code x}; S constructs T just before it
     * starts it. Main starts R, then S, joins both, and only then starts T2.
     *
     * <p>Tasks are numbered when they are constructed: main is 1, R is 2, S is 3, and the first of
     * T and T2 is 4, the other 5. No other thread runs between the construction of T2 and the write
     * of {@code x}. If T reads 0, the write comes after the read, so T2 is constructed after T: T
     * is task 4. If R writes {@code x} before S runs, T2 is task 4 and T is task 5.
     *
     * @param name the name of the symbolic integer
     * @return the execution
     */
    public Execution idOfTheEvaluatorDiffers(String name) {
        Cell c = new Cell();
        Holder<Execution> result = new Holder<>();
        runWithDifferentIds(c, evaluateReadEvaluate(c, name, result), () -> {});
        return result.get();
    }

    /**
     * The threads of {@link #idOfTheEvaluatorDiffers}, with another body of T. T reads {@code x}
     * only if its first evaluation is true, and otherwise takes the first result for the second.
     * After the joins, main asserts that the two results are the same.
     *
     * @param name the name of the symbolic integer
     * @return the execution
     */
    public Execution idDiffersAndMainAsserts(String name) {
        Cell c = new Cell();
        Holder<Execution> result = new Holder<>();
        runWithDifferentIds(c, evaluateAgainIfTrue(c, name, result), () -> {});
        JmcAssert.check(
                result.get().before() == result.get().after(), "the two evaluations differ");
        return result.get();
    }

    /**
     * The threads of {@link #idDiffersAndMainAsserts}, but main asserts in a finally block that T
     * has stored a result. This holds whenever T has ended. If main is stopped by an exception
     * while it waits for the other threads, the block runs before T has stored anything.
     *
     * @param name the name of the symbolic integer
     * @return the execution
     */
    public Execution idDiffersAndMainAssertsInFinally(String name) {
        Cell c = new Cell();
        Holder<Execution> result = new Holder<>();
        // Read here: in the finally block it could be a step at which main is stopped.
        Holder<Boolean> asserted = assertedWithoutAResult;
        runWithDifferentIds(
                c,
                evaluateAgainIfTrue(c, name, result),
                () -> {
                    boolean stored = result.get() != null;
                    if (!stored) {
                        asserted.set(true);
                    }
                    JmcAssert.check(stored, "T has stored no result");
                });
        return result.get();
    }

    /**
     * A body of T: evaluates {@code u == 42}, and only if the result is true reads {@code x} and
     * evaluates it again.
     *
     * @param c the shared location
     * @param name the name of the symbolic integer
     * @param result where T stores its execution
     * @return the body
     */
    private static Runnable evaluateAgainIfTrue(Cell c, String name, Holder<Execution> result) {
        return () -> {
            SymbolicInteger u = new SymbolicInteger(name);
            boolean before = isCompared(u);
            int read = -1;
            boolean after = before;
            if (before) {
                read = c.x;
                after = isCompared(u);
            }
            result.set(new Execution(before, read, after, u.getName()));
        };
    }

    /**
     * Runs R, S, T and T2 as described at {@link #idOfTheEvaluatorDiffers}.
     *
     * @param c the shared location
     * @param bodyOfT the body of T
     * @param atEnd what main runs after the joins of R and S, also if an exception stops it in one
     *     of them or in the start of S, where it waits until it is scheduled again
     */
    private static void runWithDifferentIds(Cell c, Runnable bodyOfT, Runnable atEnd) {
        Holder<Thread> idle = new Holder<>();
        Thread r =
                new Thread(
                        () -> {
                            idle.set(new Thread(() -> {}));
                            c.x = 1;
                        });
        Thread s =
                new Thread(
                        () -> {
                            Thread t = new Thread(bodyOfT);
                            t.start();
                            join(t);
                        });
        r.start();
        try {
            s.start();
            join(r);
            join(s);
        } finally {
            atEnd.run();
        }
        Thread t2 = idle.get();
        t2.start();
        join(t2);
    }

    /**
     * As {@link #idOfTheEvaluatorDiffers}, but main constructs all threads, in the order R, T, S,
     * T2, before it starts any: T is task 3 in every execution.
     *
     * @param name the name of the symbolic integer
     * @return the execution
     */
    public Execution idOfTheEvaluatorIsFixed(String name) {
        Cell c = new Cell();
        Holder<Execution> result = new Holder<>();
        Thread r = new Thread(() -> c.x = 1);
        Thread t = new Thread(evaluateReadEvaluate(c, name, result));
        Thread s =
                new Thread(
                        () -> {
                            t.start();
                            join(t);
                        });
        Thread t2 = new Thread(() -> {});
        r.start();
        s.start();
        join(r);
        join(s);
        t2.start();
        join(t2);
        return result.get();
    }

    /**
     * The body of A: creates u and evaluates {@code u != 42} twice. A new symbolic integer has an
     * arbitrary value, so the first evaluation is explored with the result true first.
     *
     * @param name the name of the symbolic integer
     * @param read the value that main read
     * @param result where A stores the execution
     * @return the body
     */
    private static Runnable evaluateTwice(
            String name, Holder<Integer> read, Holder<Execution> result) {
        return () -> {
            SymbolicInteger u = new SymbolicInteger(name);
            boolean before =
                    new SymbolicFormula().evaluate(new ArithmeticFormula().neq(u, COMPARED));
            boolean after =
                    new SymbolicFormula().evaluate(new ArithmeticFormula().neq(u, COMPARED));
            result.set(new Execution(before, read.get(), after, u.getName()));
        };
    }

    /**
     * Main reads {@code x} and starts A before B if it read 0, and B before A otherwise.
     *
     * @param c the shared location
     * @param read where main stores the value
     * @param a the thread that evaluates
     * @param b an idle thread
     */
    private static void startInOrderOfRead(Cell c, Holder<Integer> read, Thread a, Thread b) {
        read.set(c.x);
        if (read.get() == 0) {
            a.start();
            b.start();
        } else {
            b.start();
            a.start();
        }
    }

    /**
     * Main constructs A, B and W, in this order, so A is task 2 in every execution. It starts W,
     * which writes {@code x = 1}, and then runs {@link #startInOrderOfRead}: the second thread that
     * main starts is A in some executions and B in others.
     *
     * @param name the name of the symbolic integer
     * @return the execution
     */
    public Execution orderOfStartsDiffers(String name) {
        Cell c = new Cell();
        Holder<Integer> read = new Holder<>();
        Holder<Execution> result = new Holder<>();
        Thread a = new Thread(evaluateTwice(name, read, result));
        Thread b = new Thread(() -> {});
        Thread w = new Thread(() -> c.x = 1);
        w.start();
        startInOrderOfRead(c, read, a, b);
        join(a);
        join(b);
        join(w);
        return result.get();
    }

    /**
     * As {@link #orderOfStartsDiffers}, but W is started by a thread S that main starts in its
     * place. Main constructs A, B, W and S, in this order, so A is task 2 in every execution. The
     * start of W comes after those of A and B in the first execution under FIFO, so A evaluates
     * before W writes.
     *
     * @param name the name of the symbolic integer
     * @return the execution
     */
    public Execution orderOfStartsDiffersAndWriteIsLate(String name) {
        Cell c = new Cell();
        Holder<Integer> read = new Holder<>();
        Holder<Execution> result = new Holder<>();
        Thread a = new Thread(evaluateTwice(name, read, result));
        Thread b = new Thread(() -> {});
        Thread w = new Thread(() -> c.x = 1);
        Thread s =
                new Thread(
                        () -> {
                            w.start();
                            join(w);
                        });
        s.start();
        startInOrderOfRead(c, read, a, b);
        join(a);
        join(b);
        join(s);
        return result.get();
    }
}
