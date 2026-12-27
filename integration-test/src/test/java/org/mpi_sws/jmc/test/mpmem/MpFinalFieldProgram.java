package org.mpi_sws.jmc.test.mpmem;

import java.awt.Point;
import java.util.Arrays;
import java.util.List;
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
        int[] numbers = new int[2];
        Arrays.fill(numbers, 3);
        MpProcess.Handle reader = MpProcess.spawn("reader", () -> seen.add("" + numbers[1]));
        numbers[1] = 7;
        reader.await();
    }
}
