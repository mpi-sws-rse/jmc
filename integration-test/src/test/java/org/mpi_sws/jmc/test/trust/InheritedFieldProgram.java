package org.mpi_sws.jmc.test.trust;

import java.util.function.Consumer;

/** Two threads that access one field, or two fields of one name, through a class and its subclass. */
final class InheritedFieldProgram {

    static class Base {
        static int x;
        static int y;
        int f;
    }

    static class Derived extends Base {
        static int y;
    }

    private InheritedFieldProgram() {}

    /**
     * Runs the program once.
     *
     * @param access the fields to access; the first thread writes 1, the second reads
     * @param read gets the value that the second thread has read
     */
    static void execute(String access, Consumer<Integer> read) {
        Base.x = 0;
        Base.y = 0;
        Derived.y = 0;
        Derived d = new Derived();
        int[] result = new int[1];
        Thread writer = new Thread(() -> write(access, d));
        Thread reader = new Thread(() -> result[0] = read(access, d));
        writer.start();
        reader.start();
        try {
            writer.join();
            reader.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        read.accept(result[0]);
    }

    private static void write(String access, Derived d) {
        switch (access) {
            case "INHERITED_STATIC", "SAME_NAME" -> Base.x = 1;
            case "INHERITED_STATIC_WRITTEN_BELOW" -> Derived.x = 1;
            case "HIDDEN_STATIC" -> Base.y = 1;
            case "INHERITED_INSTANCE" -> ((Base) d).f = 1;
            default -> throw new IllegalArgumentException(access);
        }
    }

    private static int read(String access, Derived d) {
        return switch (access) {
            case "INHERITED_STATIC" -> Derived.x;
            case "INHERITED_STATIC_WRITTEN_BELOW", "SAME_NAME" -> Base.x;
            case "HIDDEN_STATIC" -> Derived.y;
            case "INHERITED_INSTANCE" -> d.f;
            default -> throw new IllegalArgumentException(access);
        };
    }
}
