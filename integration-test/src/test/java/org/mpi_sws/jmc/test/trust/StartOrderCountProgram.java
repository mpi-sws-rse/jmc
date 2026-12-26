package org.mpi_sws.jmc.test.trust;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * The programs of {@link StartOrderCountTest} (instrumented: their threads and field accesses are
 * rewritten by the agent). In most, a thread starts another one and goes on with an access to the
 * field {@code x}, which the started thread or a third one also accesses. Local arrays hold what a
 * thread read: their elements are not shared-memory events. Each program returns its outcome and
 * its signature, taken after all threads are joined.
 *
 * <p>The signature names the write that each read of a thread read from, the order of the writes,
 * and the order of the critical sections. The writes of one location have different values, none of
 * them 0, so the value of a read tells its source. The two orders are recorded by {@link Order},
 * which is not instrumented: a record is no event and no point where the scheduler can switch
 * threads, so the executions of a program are the same with and without it. A thread records a
 * write just before it makes it. The scheduler switches threads after an access, not before it, so
 * no other thread runs between the record and the write. A critical section is recorded inside it.
 *
 * <p>The runtime gives a thread its task id when the thread is constructed. Where a comment below
 * names ids, main constructs all threads, so a thread has the same id in every execution; the
 * ids are counted from main, which is 0. In the other programs threads other than main construct
 * threads concurrently, so the id of a thread can differ between two executions.
 */
public class StartOrderCountProgram {

    /** The shared location, initially 0. */
    static final class Cell {
        /** The field that the threads access. */
        int x;
    }

    /**
     * What one execution of a program did.
     *
     * @param outcome the values the program returns
     * @param signature the sources of its reads and its orders, which identify the execution
     */
    @JmcIgnoreInstrumentation
    public record Execution(String outcome, String signature) {}

    /**
     * The order in which the threads of one execution did something: the writes of one location, or
     * the critical sections of one lock.
     */
    @JmcIgnoreInstrumentation
    static final class Order {
        /** The names of the recorded steps, in order. */
        private final List<String> names = new ArrayList<>();

        /** The name of the write of each value; 0 is the initial value. */
        private final Map<Integer, String> writes = new HashMap<>(Map.of(0, "init"));

        /** Records a step, such as a critical section, by the name of its thread. */
        void add(String name) {
            names.add(name);
        }

        /** Records a write that the calling thread makes next. */
        void write(String name, int value) {
            names.add(name);
            writes.put(value, name);
        }

        /** The write that a read of this value read from. */
        String source(int value) {
            return writes.getOrDefault(value, "no write of " + value);
        }

        /** The steps, in order. */
        @Override
        public String toString() {
            return String.join(" ", names);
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

    /**
     * {@code a = x; x = a + 10} in the started thread, {@code x = 5; x = 6} in main.
     *
     * @return the execution; its outcome is {@code a} and the final value of {@code x}
     */
    public Execution starterWritesTwice() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        Thread t =
                new Thread(
                        () -> {
                            a[0] = c.x;
                            writes.write("W", a[0] + 10);
                            c.x = a[0] + 10;
                        });
        t.start();
        writes.write("W5", 5);
        c.x = 5;
        writes.write("W6", 6);
        c.x = 6;
        join(t);
        int last = c.x;
        return new Execution(
                a[0] + "," + last,
                "a=" + writes.source(a[0]) + "; " + writes);
    }

    /**
     * {@code x = 1; x = 2} in the started thread, {@code a = x; b = x} in main.
     *
     * @return the execution; its outcome is {@code a} and {@code b}
     */
    public Execution starterReadsTwice() {
        Cell c = new Cell();
        Order writes = new Order();
        Thread t =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            writes.write("W2", 2);
                            c.x = 2;
                        });
        t.start();
        int a = c.x;
        int b = c.x;
        join(t);
        return new Execution(
                a + "," + b,
                "a=" + writes.source(a) + ", b=" + writes.source(b) + "; " + writes);
    }

    /**
     * {@code a = x; b = x} in the started thread, {@code x = 1; x = 2} in main.
     *
     * @return the execution; its outcome is {@code a} and {@code b}
     */
    public Execution startedReadsTwice() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] r = {-1, -1};
        Thread t =
                new Thread(
                        () -> {
                            r[0] = c.x;
                            r[1] = c.x;
                        });
        t.start();
        writes.write("W1", 1);
        c.x = 1;
        writes.write("W2", 2);
        c.x = 2;
        join(t);
        return new Execution(
                r[0] + "," + r[1],
                "a=" + writes.source(r[0]) + ", b=" + writes.source(r[1]) + "; " + writes);
    }

    /**
     * As {@link #starterWritesTwice}, one level down: main starts T1 and joins it; T1 starts T2,
     * writes {@code x = 5; x = 6} and joins T2, which runs {@code a = x; x = a + 10}.
     *
     * @return the execution; its outcome is {@code a} and the final value of {@code x}
     */
    public Execution nestedStart() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        Thread t1 =
                new Thread(
                        () -> {
                            Thread t2 =
                                    new Thread(
                                            () -> {
                                                a[0] = c.x;
                                                writes.write("W", a[0] + 10);
                                                c.x = a[0] + 10;
                                            });
                            t2.start();
                            writes.write("W5", 5);
                            c.x = 5;
                            writes.write("W6", 6);
                            c.x = 6;
                            join(t2);
                        });
        t1.start();
        join(t1);
        int last = c.x;
        return new Execution(
                a[0] + "," + last,
                "a=" + writes.source(a[0]) + "; " + writes);
    }

    /** A thread whose body is empty: only its start and its end are events. */
    private static Thread idle() {
        return new Thread(() -> {});
    }

    /**
     * X runs {@code x = 1} and starts T2. S starts T and runs {@code r = x}. T and T2 are idle.
     * Main constructs T, T2, X, S in this order (tasks 1 to 4), starts X, then S, and joins all.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution starterReadsAfterAnotherStart() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] r = {-1};
        Thread t = idle();
        Thread t2 = idle();
        Thread x =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            t2.start();
                        });
        Thread s =
                new Thread(
                        () -> {
                            t.start();
                            r[0] = c.x;
                        });
        x.start();
        s.start();
        join(x);
        join(s);
        join(t);
        join(t2);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes);
    }

    /**
     * As {@link #starterReadsAfterAnotherStart}, with {@code x = 2} in S instead of the read.
     *
     * @return the execution; its outcome is the final value of {@code x}
     */
    public Execution starterWritesAfterAnotherStart() {
        Cell c = new Cell();
        Order writes = new Order();
        Thread t = idle();
        Thread t2 = idle();
        Thread x =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            t2.start();
                        });
        Thread s =
                new Thread(
                        () -> {
                            t.start();
                            writes.write("W2", 2);
                            c.x = 2;
                        });
        x.start();
        s.start();
        join(x);
        join(s);
        join(t);
        join(t2);
        int last = c.x;
        return new Execution(
                String.valueOf(last),
                writes.toString());
    }

    /**
     * X runs {@code x = 1} and starts T2. Main starts X, starts T and runs {@code r = x}. T and T2
     * are idle. Main constructs T, T2, X in this order (tasks 1 to 3) and joins all at the end.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution mainReadsAfterItsStart() {
        Cell c = new Cell();
        Order writes = new Order();
        Thread t = idle();
        Thread t2 = idle();
        Thread x =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            t2.start();
                        });
        x.start();
        t.start();
        int r = c.x;
        join(x);
        join(t);
        join(t2);
        return new Execution(
                String.valueOf(r),
                "r=" + writes.source(r) + "; " + writes);
    }

    /**
     * As {@link #mainReadsAfterItsStart}, but main starts and joins an idle thread P between the
     * starts of X and T, which lets X run before T is started. Main constructs T, T2, X, P in
     * this order (tasks 1 to 4).
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution mainReadsAfterAnotherStart() {
        Cell c = new Cell();
        Order writes = new Order();
        Thread t = idle();
        Thread t2 = idle();
        Thread x =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            t2.start();
                        });
        Thread p = idle();
        x.start();
        p.start();
        join(p);
        t.start();
        int r = c.x;
        join(x);
        join(t);
        join(t2);
        return new Execution(
                String.valueOf(r),
                "r=" + writes.source(r) + "; " + writes);
    }

    /**
     * A runs {@code r = x}. S starts the idle T and runs {@code x = 1}. Main constructs T, A, S in
     * this order (tasks 1 to 3), starts A, then S, and joins all.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution readerBeforeStarterWrites() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] r = {-1};
        Thread t = idle();
        Thread a = new Thread(() -> r[0] = c.x);
        Thread s =
                new Thread(
                        () -> {
                            t.start();
                            writes.write("W1", 1);
                            c.x = 1;
                        });
        a.start();
        s.start();
        join(a);
        join(s);
        join(t);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes);
    }

    /**
     * S1 starts the idle T1 and runs {@code x = 1}; S2 starts the idle T2 and runs {@code x = 2}; R
     * runs {@code a = x}. Main constructs T1, T2, S1, S2, R in this order (tasks 1 to 5), starts
     * S1, S2, R in this order, and joins all.
     *
     * @return the execution; its outcome is {@code a} and the final value of {@code x}
     */
    public Execution twoStartersReaderLast() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        Thread t1 = idle();
        Thread t2 = idle();
        Thread s1 = startThenWrite(c, writes, t1, 1);
        Thread s2 = startThenWrite(c, writes, t2, 2);
        Thread r = new Thread(() -> a[0] = c.x);
        s1.start();
        s2.start();
        r.start();
        join(s1);
        join(s2);
        join(r);
        join(t1);
        join(t2);
        int last = c.x;
        return new Execution(
                a[0] + "," + last,
                "a=" + writes.source(a[0]) + "; " + writes);
    }

    /**
     * As {@link #twoStartersReaderLast}, with R first: main constructs T1, T2, R, S1, S2 in this
     * order (tasks 1 to 5) and starts R, S1, S2 in this order.
     *
     * @return the execution; its outcome is {@code a} and the final value of {@code x}
     */
    public Execution twoStartersReaderFirst() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        Thread t1 = idle();
        Thread t2 = idle();
        Thread r = new Thread(() -> a[0] = c.x);
        Thread s1 = startThenWrite(c, writes, t1, 1);
        Thread s2 = startThenWrite(c, writes, t2, 2);
        r.start();
        s1.start();
        s2.start();
        join(r);
        join(s1);
        join(s2);
        join(t1);
        join(t2);
        int last = c.x;
        return new Execution(
                a[0] + "," + last,
                "a=" + writes.source(a[0]) + "; " + writes);
    }

    /** A thread that starts another one and then writes the value to {@code x}. */
    private static Thread startThenWrite(Cell c, Order writes, Thread started, int value) {
        return new Thread(
                () -> {
                    started.start();
                    writes.write("W" + value, value);
                    c.x = value;
                });
    }

    /**
     * Main starts T, then reads {@code a = x} in a critical section. T runs {@code x = 1} and then
     * an empty critical section of the same {@link ReentrantLock}. T is task 1.
     *
     * @return the execution; its outcome is {@code a}
     */
    public Execution lockAfterStart() {
        Cell c = new Cell();
        Order sections = new Order();
        Order writes = new Order();
        ReentrantLock lock = new ReentrantLock();
        Thread t =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            lock.lock();
                            sections.add("T");
                            lock.unlock();
                        });
        t.start();
        lock.lock();
        sections.add("main");
        int a = c.x;
        lock.unlock();
        join(t);
        return new Execution(
                String.valueOf(a),
                "a=" + writes.source(a) + "; " + writes + "; " + sections);
    }

    /**
     * As {@link #lockAfterStart}, with {@code synchronized} blocks.
     *
     * @return the execution; its outcome is {@code a}
     */
    public Execution monitorAfterStart() {
        Cell c = new Cell();
        Order sections = new Order();
        Order writes = new Order();
        Object lock = new Object();
        int[] a = {-1};
        Thread t =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            synchronized (lock) {
                                sections.add("T");
                            }
                        });
        t.start();
        synchronized (lock) {
            sections.add("main");
            a[0] = c.x;
        }
        join(t);
        return new Execution(
                String.valueOf(a[0]),
                "a=" + writes.source(a[0]) + "; " + writes + "; " + sections);
    }

    /**
     * As {@link #readerBeforeStarterWrites}, with the read of A and the write of S each in a
     * critical section of one {@link ReentrantLock}; S starts T before it takes the lock.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution lockedWriteAfterStart() {
        Cell c = new Cell();
        Order sections = new Order();
        Order writes = new Order();
        ReentrantLock lock = new ReentrantLock();
        int[] r = {-1};
        Thread t = idle();
        Thread a =
                new Thread(
                        () -> {
                            lock.lock();
                            sections.add("A");
                            r[0] = c.x;
                            lock.unlock();
                        });
        Thread s =
                new Thread(
                        () -> {
                            t.start();
                            lock.lock();
                            sections.add("S");
                            writes.write("W1", 1);
                            c.x = 1;
                            lock.unlock();
                        });
        a.start();
        s.start();
        join(a);
        join(s);
        join(t);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes + "; " + sections);
    }

    /**
     * As {@link #lockedWriteAfterStart}, with {@code synchronized} blocks.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution monitorWriteAfterStart() {
        Cell c = new Cell();
        Order sections = new Order();
        Order writes = new Order();
        Object lock = new Object();
        int[] r = {-1};
        Thread t = idle();
        Thread a =
                new Thread(
                        () -> {
                            synchronized (lock) {
                                sections.add("A");
                                r[0] = c.x;
                            }
                        });
        Thread s =
                new Thread(
                        () -> {
                            t.start();
                            synchronized (lock) {
                                sections.add("S");
                                writes.write("W1", 1);
                                c.x = 1;
                            }
                        });
        a.start();
        s.start();
        join(a);
        join(s);
        join(t);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes + "; " + sections);
    }

    /**
     * X runs {@code x = 1} and starts the idle T2. S starts T, which runs {@code r = x}. Main
     * constructs T, T2, X, S in this order (tasks 1 to 4), starts X, then S, and joins all.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution startedReaderAndAnotherStart() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] r = {-1};
        Thread t = new Thread(() -> r[0] = c.x);
        Thread t2 = idle();
        Thread x =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            t2.start();
                        });
        Thread s = new Thread(() -> t.start());
        x.start();
        s.start();
        join(x);
        join(s);
        join(t);
        join(t2);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes);
    }

    /**
     * As {@link #startedReaderAndAnotherStart}, but X constructs, starts and joins T2, and S
     * constructs, starts and joins T.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution starterConstructsReader() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] r = {-1};
        Thread x =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                            startAndJoin(idle());
                        });
        Thread s = new Thread(() -> startAndJoin(new Thread(() -> r[0] = c.x)));
        x.start();
        s.start();
        join(x);
        join(s);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes);
    }

    /** Starts a thread and waits for its end. */
    private static void startAndJoin(Thread thread) {
        thread.start();
        join(thread);
    }

    /**
     * S1 constructs and starts T1, which runs {@code a = x}, runs {@code x = 1} and joins T1. S2
     * constructs, starts and joins T2, which runs {@code x = 2}.
     *
     * @return the execution; its outcome is {@code a} and the final value of {@code x}
     */
    public Execution startersConstructReaderAndWriter() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        Thread s1 =
                new Thread(
                        () -> {
                            Thread t1 = new Thread(() -> a[0] = c.x);
                            t1.start();
                            writes.write("W1", 1);
                            c.x = 1;
                            join(t1);
                        });
        Runnable bodyOfT2 =
                () -> {
                    writes.write("W2", 2);
                    c.x = 2;
                };
        Thread s2 = new Thread(() -> startAndJoin(new Thread(bodyOfT2)));
        s1.start();
        s2.start();
        join(s1);
        join(s2);
        int last = c.x;
        return new Execution(
                a[0] + "," + last,
                "a=" + writes.source(a[0]) + "; " + writes);
    }

    /**
     * S1 constructs T1, runs {@code x = 1}, and starts and joins T1, which runs {@code b = x}. S2
     * constructs T2, runs {@code a = x}, and starts and joins T2, which runs {@code x = 2}. The
     * access between construction and start lets the threads be started in the order opposite to
     * that of their construction.
     *
     * @return the execution; its outcome is {@code a}, {@code b} and the final value of {@code x}
     */
    public Execution accessBetweenConstructionAndStart() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        int[] b = {-1};
        Thread s1 =
                new Thread(
                        () -> {
                            Thread t1 = new Thread(() -> b[0] = c.x);
                            writes.write("W1", 1);
                            c.x = 1;
                            startAndJoin(t1);
                        });
        Thread s2 =
                new Thread(
                        () -> {
                            Thread t2 =
                                    new Thread(
                                            () -> {
                                                writes.write("W2", 2);
                                                c.x = 2;
                                            });
                            a[0] = c.x;
                            startAndJoin(t2);
                        });
        s1.start();
        s2.start();
        join(s1);
        join(s2);
        int last = c.x;
        return new Execution(
                a[0] + "," + b[0] + "," + last,
                "a=" + writes.source(a[0]) + ", b=" + writes.source(b[0]) + "; " + writes);
    }

    /**
     * Two concurrent chains of starts. A constructs, starts and joins C; C constructs and starts
     * D, which runs {@code a = x}, runs {@code x = 1} and joins D. B constructs, starts and joins
     * F, which runs {@code b = x; x = 2}.
     *
     * @return the execution; its outcome is {@code a}, {@code b} and the final value of {@code x}
     */
    public Execution startedThreadStartsAnother() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] a = {-1};
        int[] b = {-1};
        Runnable bodyOfC =
                () -> {
                    Thread d = new Thread(() -> a[0] = c.x);
                    d.start();
                    writes.write("W1", 1);
                    c.x = 1;
                    join(d);
                };
        Runnable bodyOfF =
                () -> {
                    b[0] = c.x;
                    writes.write("W2", 2);
                    c.x = 2;
                };
        Thread first = new Thread(() -> startAndJoin(new Thread(bodyOfC)));
        Thread second = new Thread(() -> startAndJoin(new Thread(bodyOfF)));
        first.start();
        second.start();
        join(first);
        join(second);
        int last = c.x;
        return new Execution(
                a[0] + "," + b[0] + "," + last,
                "a=" + writes.source(a[0]) + ", b=" + writes.source(b[0]) + "; " + writes);
    }

    /** Two shared locations, initially 0. */
    static final class Pair {
        /** Written by main and read second. */
        int x;

        /** Written by T2 and read first. */
        int y;
    }

    /**
     * Main starts T1 and T2 and then runs {@code x = 1}. T1 runs {@code a = y; b = x}, T2 runs
     * {@code y = 1}.
     *
     * @return the execution; its outcome is {@code a} and {@code b}
     */
    public Execution mainWritesAfterTwoStarts() {
        Pair p = new Pair();
        Order writesOfX = new Order();
        Order writesOfY = new Order();
        int[] a = {-1};
        int[] b = {-1};
        Thread t1 =
                new Thread(
                        () -> {
                            a[0] = p.y;
                            b[0] = p.x;
                        });
        Thread t2 =
                new Thread(
                        () -> {
                            writesOfY.write("Wy", 1);
                            p.y = 1;
                        });
        t1.start();
        t2.start();
        writesOfX.write("Wx", 1);
        p.x = 1;
        join(t1);
        join(t2);
        return new Execution(
                a[0] + "," + b[0],
                "a=" + writesOfY.source(a[0]) + ", b=" + writesOfX.source(b[0]));
    }

    /**
     * Main starts T1, then constructs and starts T2, which runs {@code x = 1}. T1 constructs,
     * starts and joins T3, which runs {@code r = x}.
     *
     * @return the execution; its outcome is {@code r}
     */
    public Execution nestedReaderAndLaterWriter() {
        Cell c = new Cell();
        Order writes = new Order();
        int[] r = {-1};
        Thread t1 = new Thread(() -> startAndJoin(new Thread(() -> r[0] = c.x)));
        t1.start();
        Thread t2 =
                new Thread(
                        () -> {
                            writes.write("W1", 1);
                            c.x = 1;
                        });
        t2.start();
        join(t1);
        join(t2);
        return new Execution(
                String.valueOf(r[0]),
                "r=" + writes.source(r[0]) + "; " + writes);
    }

    /**
     * Main constructs the idle T2 and then T1 (tasks 1 and 2), starts T1, runs {@code a = x} in a
     * critical section, and only then starts T2. T1 runs {@code x = 1} in a critical section of
     * the same {@link ReentrantLock}. The threads are started in the order opposite to that of
     * their construction, and T1 can wait for the lock while T2 is not started.
     *
     * @return the execution; its outcome is {@code a}
     */
    public Execution lockedBeforeTheOtherStart() {
        Cell c = new Cell();
        Order sections = new Order();
        Order writes = new Order();
        ReentrantLock lock = new ReentrantLock();
        Thread t2 = idle();
        Thread t1 =
                new Thread(
                        () -> {
                            lock.lock();
                            sections.add("T1");
                            writes.write("W1", 1);
                            c.x = 1;
                            lock.unlock();
                        });
        t1.start();
        lock.lock();
        sections.add("main");
        int a = c.x;
        lock.unlock();
        t2.start();
        join(t1);
        join(t2);
        return new Execution(
                String.valueOf(a),
                "a=" + writes.source(a) + "; " + writes + "; " + sections);
    }
}
