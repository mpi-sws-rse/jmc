package org.mpi_sws.jmcagentfixtures.statics;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntSupplier;

/** Static-initialization shapes compiled by javac, one nested class each. */
public final class Shapes {

    /** Not instantiable. */
    private Shapes() {}

    /** A static initializer and a static synchronized method. */
    public static class SyncWithClinit {
        /** State. */
        public static int x = 1;

        /** Increments x under the class lock. */
        public static synchronized void inc() {
            x++;
        }
    }

    /** Only a static synchronized method: no field, no initializer. */
    public static class SyncOnly {
        /**
         * Returns one.
         *
         * @return 1
         */
        public static synchronized int one() {
            return 1;
        }
    }

    /** Only an assertion in a static synchronized method: the initializer is the assertion prologue. */
    public static class SyncAssertOnly {
        /**
         * Checks.
         *
         * @param a a value
         */
        public static synchronized void check(int a) {
            assert a > 0;
        }
    }

    /** Static executor fields. */
    public static class Executor {
        /** A final pool. */
        public static final ExecutorService POOL = Executors.newFixedThreadPool(2);

        /** A non-final pool. */
        public static ExecutorService pool2 = Executors.newSingleThreadExecutor();
    }

    /** Static scheduled-executor and executor fields, initialized without any factory call. */
    public static class ScheduledExecutor {
        /** A scheduled pool field. */
        public static ScheduledExecutorService sched = none();

        /** A final scheduled pool field. */
        public static final ScheduledExecutorService SCHED_FINAL = none();

        /** A plain pool field, for comparison. */
        public static ExecutorService plain = null;

        /**
         * Returns no executor.
         *
         * @return {@code null}
         */
        static ScheduledExecutorService none() {
            return null;
        }
    }

    /** No initializer: only resettable fields with default values. */
    public static class ResetOnly {
        /** State. */
        public static int counter;

        /** State. */
        public static Object ref;

        /** State. */
        public static double d;
    }

    /** Constants only. */
    public static class ConstantsOnly {
        /** A constant. */
        public static final int A = 1;

        /** A constant. */
        public static final String B = "b";

        /** A constant. */
        public static final long L = Long.MIN_VALUE;

        /** A constant. */
        public static final double D = Double.NaN;
    }

    /** Constants and an assertion: the initializer is the assertion prologue only. */
    public static class ConstantsAndAssert {
        /** A constant. */
        public static final int A = 1;

        /**
         * Checks.
         *
         * @param a a value
         */
        public void check(int a) {
            assert a > 0;
        }
    }

    /** An interface with constants only. */
    public interface ConstIface {
        /** A constant. */
        int A = 1;
    }

    /** An interface with a static initializer. */
    public interface ClinitIface {
        /** Not a constant. */
        Object O = new Object();
    }

    /** An enum. */
    public enum Color {
        /** One. */
        RED,
        /** Two. */
        GREEN
    }

    /** A class with a finalizer and static state. */
    public static class WithFinalizer {
        /** State. */
        public static int x = 1;

        /** {@inheritDoc} */
        @Override
        @SuppressWarnings({"deprecation", "removal"})
        protected void finalize() {}
    }

    /** Retyped static finals. */
    public static class Retyped {
        /** Retyped lock. */
        public static final ReentrantLock LOCK = new ReentrantLock();

        /** Retyped atomic. */
        public static final AtomicInteger COUNT = new AtomicInteger();

        /** Retyped thread. */
        public static final Thread T = new Thread(() -> {});

        /**
         * Reads the lock.
         *
         * @return it
         */
        public static ReentrantLock lock() {
            return LOCK;
        }
    }

    /** A Thread subclass with static state. */
    public static class Worker extends Thread {
        /** State. */
        public static int n = 1;

        /** {@inheritDoc} */
        @Override
        public void run() {
            n++;
        }
    }

    /** A static initializer with try/catch, switches, a loop and a lambda. */
    public static class Complex {
        /** State. */
        public static int a;

        /** State. */
        public static String s;

        /** State. */
        public static final IntSupplier SUP;

        static {
            int k = 0;
            for (int i = 0; i < 3; i++) {
                k += i;
            }
            switch (k) {
                case 1:
                    a = 10;
                    break;
                case 3:
                    a = 30;
                    break;
                case 100:
                    a = 100;
                    break;
                default:
                    a = -1;
            }
            String key = "b" + k;
            switch (key) {
                case "b3":
                    s = "three";
                    break;
                case "x":
                    s = "x";
                    break;
                default:
                    s = "other";
            }
            try {
                if (k > 0) {
                    throw new IllegalStateException("k");
                }
            } catch (IllegalStateException e) {
                a += 1;
            } finally {
                a += 2;
            }
            final int captured = a;
            SUP = () -> captured + 1;
        }
    }

    /** A static final constant named X. */
    public static class SameNameConst {
        /** A constant. */
        public static final int X = 5;
    }

    /** A static final named X, written in the initializer. */
    public static class SameNameWritten {
        /** Not a constant. */
        public static final int X = Integer.parseInt("6");

        /**
         * Reads X.
         *
         * @return X
         */
        public static int read() {
            return X;
        }
    }

    /** A constant X, and a reader of another class's non-final X of the same descriptor. */
    public static class OwnerShadow {
        /** A constant. */
        public static final int X = 5;

        /**
         * Reads Plain.X.
         *
         * @return it
         */
        public static int readOther() {
            return Plain.X;
        }
    }

    /** A non-final X. */
    public static class Plain {
        /** State. */
        public static int X;
    }

    /** A class whose method name starts with $jmc but is not reserved. */
    public static class NotReserved {
        /** State. */
        public static int x = 1;

        /** A method with an unreserved $jmc name. */
        public static void $jmcX() {
            x++;
        }

        /** Another. */
        public static void jmc$x() {}

        /** Another. */
        public void run2() {}
    }
}
