package ch.qos.logback.core.util;

import org.mpi_sws.jmctests.libraries.Program;
import org.mpi_sws.jmctests.libraries.Outcomes;

/**
 * logback issue 1098. A reader refreshes the cached array while a writer changes the list. After
 * both have finished, the array must show the list's content.
 */
public final class CowHarness {
    private CowHarness() {}

    private static void check(COWArrayList<Integer> list) {
        int cached = list.asTypedArray().length;
        Outcomes.add("cached=" + cached + " size=" + list.size());
        if (cached != list.size()) {
            throw new AssertionError("stale copy: " + cached + " of " + list.size() + " elements");
        }
    }

    /** The scenario of the issue: addIfAbsent against one reader. */
    public static final class AddIfAbsent implements Program {
        public void run() throws Exception {
            COWArrayList<Integer> list = new COWArrayList<>(new Integer[0]);
            Thread reader = new Thread(() -> list.asTypedArray());
            Thread writer = new Thread(() -> list.addIfAbsent(1));
            reader.start();
            writer.start();
            reader.join();
            writer.join();
            check(list);
        }
    }

    /** A bulk operation, which marks the copy stale before it changes the list. */
    public static final class Clear implements Program {
        public void run() throws Exception {
            COWArrayList<Integer> list = new COWArrayList<>(new Integer[0]);
            list.add(1);
            Thread reader = new Thread(() -> list.asTypedArray());
            Thread writer = new Thread(() -> list.clear());
            reader.start();
            writer.start();
            reader.join();
            writer.join();
            check(list);
        }
    }

    /** The reader and the writer under one lock: no error. */
    public static final class AddIfAbsentLocked implements Program {
        public void run() throws Exception {
            COWArrayList<Integer> list = new COWArrayList<>(new Integer[0]);
            Object lock = new Object();
            Thread reader =
                    new Thread(
                            () -> {
                                synchronized (lock) {
                                    list.asTypedArray();
                                }
                            });
            Thread writer =
                    new Thread(
                            () -> {
                                synchronized (lock) {
                                    list.addIfAbsent(1);
                                }
                            });
            reader.start();
            writer.start();
            reader.join();
            writer.join();
            check(list);
        }
    }

    /** Two writers and one reader. */
    public static final class TwoWriters implements Program {
        public void run() throws Exception {
            COWArrayList<Integer> list = new COWArrayList<>(new Integer[0]);
            Thread reader = new Thread(() -> list.asTypedArray());
            Thread w1 = new Thread(() -> list.addIfAbsent(1));
            Thread w2 = new Thread(() -> list.addIfAbsent(2));
            reader.start();
            w1.start();
            w2.start();
            reader.join();
            w1.join();
            w2.join();
            check(list);
        }
    }
}
