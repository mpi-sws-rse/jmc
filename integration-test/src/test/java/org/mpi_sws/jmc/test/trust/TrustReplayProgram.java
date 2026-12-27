package org.mpi_sws.jmc.test.trust;

import java.util.function.Predicate;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;

/** Programs whose failed assertion depends on the order of the threads. */
final class TrustReplayProgram {

    private static final class State {
        int x;
        int y;
    }

    private TrustReplayProgram() {}

    /**
     * Runs a program once.
     *
     * @param name the program
     * @param end gets the values read, and returns whether to check the assertion on them; if
     *     not, the program goes on with more events
     */
    static void execute(String name, Predicate<String> end) {
        State s = new State();
        int[] r = new int[2];
        switch (name) {
            case "main only" -> {
                s.x = 1;
                r[0] = s.x;
                finish(s, r, r[0] == 0, end);
            }
            case "two threads" -> {
                run(() -> r[0] = add(s), () -> r[1] = add(s));
                finish(s, r, r[0] + r[1] == 3, end);
            }
            case "message" -> {
                run(
                        () -> {
                            s.x = 1;
                            s.y = 1;
                        },
                        () -> {
                            r[0] = s.y;
                            r[1] = s.x;
                        });
                finish(s, r, r[0] + r[1] < 2, end);
            }
            case "locks" -> {
                JmcReentrantLock lock = new JmcReentrantLock();
                run(() -> r[0] = addLocked(s, lock), () -> r[1] = addLocked(s, lock));
                finish(s, r, r[0] < r[1], end);
            }
            case "monitors" -> {
                run(() -> r[0] = addInMonitor(s), () -> r[1] = addInMonitor(s));
                finish(s, r, r[0] < r[1], end);
            }
            case "notification before" -> {
                synchronized (s) {
                    s.notifyAll();
                }
                run(() -> r[0] = addInMonitor(s), () -> r[1] = addInMonitor(s));
                finish(s, r, r[0] < r[1], end);
            }
            case "unjoined threads" -> {
                new Thread(() -> s.x = 1).start();
                new Thread(() -> s.y = 1).start();
                r[0] = s.x;
                r[1] = s.y;
                finish(s, r, r[0] <= r[1], end);
            }
            case "unfinished thread" -> {
                new Thread(
                                () -> {
                                    s.x = 1;
                                    s.y = 1;
                                    s.x = 2;
                                })
                        .start();
                r[0] = s.x;
                finish(s, r, r[0] != 0, end);
            }
            case "main holds a lock" -> {
                JmcReentrantLock lock = new JmcReentrantLock();
                new Thread(() -> addLocked(s, lock)).start();
                lock.lock();
                r[0] = s.x;
                finish(s, r, r[0] != 0, end);
                lock.unlock();
            }
            case "symbolic in main" -> {
                new Thread(() -> s.x = 1).start();
                r[0] = s.x;
                r[1] = positive("u") ? 1 : 2;
                // Fails for both results: the replay has to give the recorded one.
                finish(s, r, false, end);
            }
            case "reads before the assertion" -> {
                run(() -> s.x = 1, () -> s.x = 2);
                r[0] = s.x;
                s.y = 5;
                r[1] = s.y;
                finish(s, r, r[0] == 2, end);
            }
            case "symbolic" -> {
                run(() -> r[0] = positive("u") ? 1 : 2, () -> r[1] = positive("v") ? 1 : 2);
                finish(s, r, r[0] != 1 || r[1] != 2, end);
            }
            case "threads that start threads" -> {
                run(
                        () -> run(() -> r[0] = add(s), () -> s.y = 1),
                        () -> run(() -> r[1] = add(s), () -> s.y = 2));
                finish(s, r, r[0] + r[1] == 3, end);
            }
            default -> throw new IllegalArgumentException(name);
        }
    }

    private static int add(State s) {
        int next = s.x + 1;
        s.x = next;
        return next;
    }

    private static boolean positive(String name) {
        SymbolicInteger u = new SymbolicInteger(name);
        return new SymbolicFormula().evaluate(new ArithmeticFormula().gt(u, 0));
    }

    private static int addLocked(State s, JmcReentrantLock lock) {
        lock.lock();
        try {
            return add(s);
        } finally {
            lock.unlock();
        }
    }

    private static int addInMonitor(State s) {
        synchronized (s) {
            return add(s);
        }
    }

    private static void run(Runnable first, Runnable second) {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void finish(State s, int[] r, boolean ok, Predicate<String> end) {
        if (end.test(r[0] + " " + r[1])) {
            if (!ok) {
                throw new AssertionError("read " + r[0] + " " + r[1]);
            }
            return;
        }
        run(() -> add(s), () -> s.y = 3);
        r[0] = s.y;
    }
}
