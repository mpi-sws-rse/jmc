package org.mpi_sws.jmc.test.mpmem;

import java.awt.Point;
import java.util.AbstractList;
import java.util.List;
import java.util.stream.IntStream;
import org.mpi_sws.jmc.api.mp.MpProcess;

/** The programs of {@link MpFinalFieldTest}. Each adds what its process has read. */
final class MpFinalFieldProgram {

    private static final class Box {
        final int number;
        final String text;

        Box(int number, String text) {
            this.number = number;
            this.text = text;
        }
    }

    private static final class Early {
        final MpProcess.Handle reader;
        final int number;

        Early(List<String> seen) {
            reader = MpProcess.spawn("reader", () -> seen.add("" + number()));
            number = 1;
        }

        private int number() {
            return number;
        }
    }

    private MpFinalFieldProgram() {}

    static void publishedBeforeTheProcessStarts(List<String> seen) {
        Box box = new Box(5, "a");
        MpProcess.spawn("reader", () -> seen.add(box.number + box.text)).await();
    }

    static void readEarly(List<String> seen) {
        new Early(seen).reader.await();
    }

    static void writtenByTheJdk(List<String> seen) {
        Point point = new Point(3, 4);
        MpProcess.Handle reader = MpProcess.spawn("reader", () -> seen.add("" + point.x));
        point.x = 7;
        reader.await();
    }

    static void anArrayFilledByTheJdk(List<String> seen) {
        // the JDK writes the elements without an event
        int[] numbers = IntStream.of(3, 3).toArray();
        MpProcess.Handle reader = MpProcess.spawn("reader", () -> seen.add("" + numbers[1]));
        numbers[1] = 7;
        reader.await();
    }

    private static final class Plain {
        int x;
    }

    private static void both(Runnable reads, Runnable writes) {
        MpProcess.Handle reader = MpProcess.spawn("reader", reads);
        MpProcess.Handle writer = MpProcess.spawn("writer", writes);
        reader.await();
        writer.await();
    }

    static void readsAFieldWithoutInitializer(List<String> seen) {
        Plain plain = new Plain();
        both(() -> seen.add("" + plain.x), () -> plain.x = 1);
    }

    static void readsWhatTheJdkHasWritten(List<String> seen) {
        Point point = new Point(3, 4);
        both(() -> seen.add("" + point.x), () -> point.x = 7);
    }

    static void readsAnElementThatTheJdkHasWritten(List<String> seen) {
        // the JDK writes the elements without an event
        int[] numbers = IntStream.of(3, 3).toArray();
        both(() -> seen.add("" + numbers[1]), () -> numbers[1] = 7);
    }

    /** A list of the program, which can use the protected field of its superclass. */
    private static final class Numbers extends AbstractList<Integer> {
        @Override
        public Integer get(int index) {
            return index;
        }

        @Override
        public int size() {
            return 1;
        }

        void setCount(int count) {
            modCount = count;
        }

        int count() {
            return modCount;
        }
    }

    static void writesAFieldOfAClosedClass(List<String> seen) {
        Numbers numbers = new Numbers();
        numbers.setCount(5);
        MpProcess.spawn("reader", () -> seen.add("" + numbers.count())).await();
    }

    static void readsAFieldOfAClosedClass(List<String> seen) {
        Numbers numbers = new Numbers();
        MpProcess.spawn("reader", () -> seen.add("" + numbers.count())).await();
    }
}
