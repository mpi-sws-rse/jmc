package org.mpi_sws.jmc.test.jmt;

/** The programs of {@link JmtFinalFieldTest}: another class reads a final field directly. */
final class JmtFinalFieldProgram {

    /** Its fields are written before anyone else has the object. */
    private static final class Box {
        final int number;
        final String text;

        Box(int number, String text) {
            this.number = number;
            this.text = text;
        }
    }

    /** Its constructor starts a thread that reads the field. */
    private static final class Early {
        final Thread reader;
        final int number;

        Early(String[] seen) {
            reader = new Thread(() -> seen[0] = numberOf(this));
            reader.start();
            number = 5;
        }
    }

    /** Its constructor writes the field and then hands out the object; Java guarantees the field from its end on. */
    private static final class HandsOut {
        final int number;

        HandsOut(Shared shared) {
            number = 5;
            shared.handedOut = this;
        }
    }

    /** Written by the constructor that is called with {@code this(...)}: guaranteed from the end of that one on. */
    private static final class InnerConstructor {
        final int number;

        InnerConstructor() {
            number = 5;
        }

        InnerConstructor(Shared shared) {
            this();
            shared.inner = this;
        }
    }

    private static class HandsOutFirst {
        HandsOutFirst(Shared shared) {
            shared.first = this;
        }

        int number() {
            return 0;
        }
    }

    /** JMC runs the initializer again before each execution that follows; no thread of the program is there yet. */
    private static final class MadeBefore {
        static final HandsOut OBJECT = new HandsOut(new Shared());
    }

    static void useMadeBefore() {
        if (MadeBefore.OBJECT.number != 5) {
            throw new IllegalStateException();
        }
    }

    private static final class Shared {
        InnerConstructor inner;
        HandsOutFirst first;
        Box box;
        HandsOut handedOut;
    }

    private JmtFinalFieldProgram() {}

    private static String numberOf(Early early) {
        return "" + early.number;
    }

    /** The object reaches the reader by a race: it sees no object, or both fields. */
    static String publishedByARace() {
        Shared shared = new Shared();
        Thread writer = new Thread(() -> shared.box = new Box(5, "a"));
        writer.start();
        Box box = shared.box;
        String result = box == null ? "none" : box.number + box.text;
        join(writer);
        return result;
    }

    /** Java also allows the result 0. */
    static String handedOutByARace() {
        Shared shared = new Shared();
        Thread writer = new Thread(() -> new HandsOut(shared));
        writer.start();
        HandsOut object = shared.handedOut;
        String result = object == null ? "none" : "" + object.number;
        join(writer);
        return result;
    }

    /** The field is there whenever the object is. */
    static String handedOutAfterTheInnerConstructor() {
        Shared shared = new Shared();
        Thread writer = new Thread(() -> new InnerConstructor(shared));
        writer.start();
        InnerConstructor object = shared.inner;
        String result = object == null ? "none" : "" + object.number;
        join(writer);
        return result;
    }

    /** The compiler adds a final field for the captured variable and writes it before {@code super(...)}. */
    static String capturedVariable() {
        Shared shared = new Shared();
        int captured = "12345".length();
        Thread writer =
                new Thread(
                        () -> {
                            new HandsOutFirst(shared) {
                                @Override
                                int number() {
                                    return captured;
                                }
                            };
                        });
        writer.start();
        HandsOutFirst object = shared.first;
        String result = object == null ? "none" : "" + object.number();
        join(writer);
        return result;
    }

    /** The object is there before the reader starts. */
    static String publishedByAStart() {
        String[] seen = new String[1];
        Box box = new Box(5, "a");
        Thread reader = new Thread(() -> seen[0] = box.number + box.text);
        reader.start();
        join(reader);
        return seen[0];
    }

    /** The reader has the object before the field is written. */
    static String readEarly() {
        String[] seen = new String[1];
        join(new Early(seen).reader);
        return seen[0];
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
