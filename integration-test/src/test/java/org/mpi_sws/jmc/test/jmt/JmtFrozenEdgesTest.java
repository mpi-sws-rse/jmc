package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Programs with three threads, one or two monitors that are entered several times, and one
 * or two reads that race with a write. Their executions have many synchronizes-with edges
 * (every exit of a monitor to every later entry of it), and the exploration has to tell which
 * sets of these edges the lazy states of an execution have frozen. With an enumeration of
 * all sets of edges (11 to 18 edges in the first five programs) the checks of the first
 * three programs did not end in three hours, the fourth took 23 minutes, and the fifth did
 * not end in 15 minutes.
 *
 * <p>The first five programs are random programs of the module {@code jmt-ref}, written as
 * Java by a generator that is not part of this repository. Their expected numbers of
 * executions are those of that module, a second implementation of the Java memory model that
 * enumerates the executions of a program directly.
 */
public class JmtFrozenEdgesTest {

    private static int n(int v) {
        return (byte) v;
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /** A monitor entered three times by one thread and twice by another, and a racing read. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(9)
    public void nestedEntriesAndRacingRead() {
        class M {
            volatile int x0;
            int x1 = 1;
            int x2 = 1;
        }

        M m = new M();
        Object k0 = new Object();
        Thread t2 =
                new Thread(
                        () -> {
                            int r1 = 0;
                            int r3 = 0;
                            r1 = m.x2;
                            synchronized (k0) {
                                r3 = m.x1;
                            }
                        });
        Thread t1 =
                new Thread(
                        () -> {
                            synchronized (k0) {
                                synchronized (k0) {
                                    synchronized (k0) {
                                        m.x2 = n(1);
                                    }
                                }
                            }
                        });
        Thread t0 =
                new Thread(
                        () -> {
                            int r0 = 0;
                            int r2 = 0;
                            synchronized (k0) {
                                synchronized (k0) {
                                    r0 = m.x2;
                                }
                                if ((r0 == n(2) ? 1 : 0) != 0) {
                                    r2 = m.x1;
                                }
                            }
                        });
        t0.start();
        t1.start();
        t2.start();
        join(t0);
        join(t1);
        join(t2);
    }

    /** A second program with nested entries of one monitor. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(9)
    public void nestedEntriesSecondProgram() {
        class M {
            volatile int x0;
            int x1;
            int x2;
        }

        M m = new M();
        Object k0 = new Object();
        Thread t2 =
                new Thread(
                        () -> {
                            int r2 = 0;
                            synchronized (k0) {
                                synchronized (k0) {
                                    r2 = m.x0;
                                }
                            }
                        });
        Thread t1 =
                new Thread(
                        () -> {
                            int r1 = 0;
                            int r3 = 0;
                            r1 = m.x2;
                            if ((r1 == n(0) ? 1 : 0) != 0) {
                                m.x2 = r1;
                            }
                            synchronized (k0) {
                                r3 = m.x1;
                            }
                        });
        Thread t0 =
                new Thread(
                        () -> {
                            int r0 = 0;
                            synchronized (k0) {
                                synchronized (k0) {
                                    synchronized (k0) {
                                        r0 = m.x2;
                                    }
                                }
                            }
                        });
        t0.start();
        t1.start();
        t2.start();
        join(t0);
        join(t1);
        join(t2);
    }

    /** A third program with nested entries of one monitor. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(10)
    public void nestedEntriesThirdProgram() {
        class M {
            int x0;
            volatile int x1;
            int x2;
        }

        M m = new M();
        Object k0 = new Object();
        Thread t2 =
                new Thread(
                        () -> {
                            int r0 = 0;
                            int r1 = 0;
                            synchronized (k0) {
                                r0 = m.x2;
                                synchronized (k0) {
                                    r1 = m.x0;
                                }
                            }
                        });
        Thread t1 =
                new Thread(
                        () -> {
                            int r2 = 0;
                            m.x0 = n(2);
                            synchronized (k0) {
                                synchronized (k0) {
                                    r2 = m.x2;
                                }
                            }
                        });
        Thread t0 =
                new Thread(
                        () -> {
                            synchronized (k0) {
                                synchronized (k0) {
                                    m.x0 = n(1);
                                }
                            }
                        });
        t0.start();
        t1.start();
        t2.start();
        join(t0);
        join(t1);
        join(t2);
    }

    /** Two monitors, none entered again by the thread that holds it; this check ended, slowly. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 14200)
    @JmcExpectExecutions(71)
    public void monitorEnteredByAllThreads() {
        class M {
            volatile int x0;
            int x1;
            int x2;
        }

        M m = new M();
        Object k0 = new Object();
        Object k1 = new Object();
        Thread t2 =
                new Thread(
                        () -> {
                            int r2 = 0;
                            synchronized (k0) {
                                r2 = m.x1;
                            }
                        });
        Thread t1 =
                new Thread(
                        () -> {
                            int r1 = 0;
                            r1 = m.x0;
                            synchronized (k0) {
                                m.x0 = r1;
                            }
                            synchronized (k1) {
                                m.x1 = r1;
                            }
                        });
        Thread t0 =
                new Thread(
                        () -> {
                            int r0 = 0;
                            synchronized (k1) {
                                synchronized (k0) {
                                    r0 = m.x0;
                                }
                            }
                        });
        t0.start();
        t1.start();
        t2.start();
        join(t0);
        join(t1);
        join(t2);
    }

    /**
     * Two reads that race with one write, under a monitor that is entered again: an execution has
     * two unjustified reads and 17 synchronizes-with edges, and two sets of frozen edges are
     * reachable for one execution and its obligations.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(14)
    public void twoRacingReadsUnderNestedEntries() {
        class M {
            volatile int x0;
            int x1;
            int x2;
        }

        M m = new M();
        Object k0 = new Object();
        Object k1 = new Object();
        Thread t2 =
                new Thread(
                        () -> {
                            int r2 = 0;
                            synchronized (k0) {
                                synchronized (k0) {
                                    r2 = m.x2;
                                }
                            }
                        });
        Thread t1 =
                new Thread(
                        () -> {
                            int r1 = 0;
                            int r3 = 0;
                            synchronized (k0) {
                                synchronized (k0) {
                                    synchronized (k0) {
                                        r1 = m.x2;
                                        r3 = m.x1;
                                    }
                                }
                            }
                        });
        Thread t0 =
                new Thread(
                        () -> {
                            int r0 = 0;
                            synchronized (k0) {
                                synchronized (k1) {
                                    r0 = m.x0;
                                    m.x1 = n(1);
                                }
                            }
                            m.x2 = n(1);
                        });
        t0.start();
        t1.start();
        t2.start();
        join(t0);
        join(t1);
        join(t2);
    }

    /**
     * The main thread enters a monitor eight times before it starts two threads, one of which
     * reads a field that the other writes. The entries of one thread are in one order, so the
     * program has the two executions of the race: the read takes the last value the main
     * thread wrote or the value the other thread writes (derived by hand). In the second the
     * read is unjustified, and the execution has 32 synchronizes-with edges; the enumeration of
     * their subsets supported 20 and ended the check with an error.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void racingReadAfterManyEntries() {
        class M {
            int x;
        }

        M m = new M();
        Object k = new Object();
        for (int i = 0; i < 8; i++) {
            synchronized (k) {
                m.x = 0;
            }
        }
        Thread t0 =
                new Thread(
                        () -> {
                            int r = m.x;
                        });
        Thread t1 =
                new Thread(
                        () -> {
                            m.x = 1;
                        });
        t0.start();
        t1.start();
        join(t0);
        join(t1);
    }
}
