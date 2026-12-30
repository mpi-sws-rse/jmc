package org.mpi_sws.jmc.test.instrumentation;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;

/**
 * Programs in which a constructor lets its object out before it writes a final field, and some in which it
 * does not. Each returns what the other thread has read.
 */
final class FinalFieldPrograms {

    private FinalFieldPrograms() {}

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the reading thread has seen. */
    private static class Seen {
        String text = "";
    }

    private static class StartsThread {
        final Thread reader;
        final int v;

        StartsThread(Seen seen) {
            reader = new Thread(() -> seen.text = "" + v());
            reader.start();
            v = 1;
        }

        int v() {
            return v;
        }
    }

    static String startsThread() {
        Seen seen = new Seen();
        join(new StartsThread(seen).reader);
        return seen.text;
    }

    private static class Two {
        final Thread reader;
        final long a;
        final Integer b;

        Two(Seen seen, boolean firstA) {
            reader = new Thread(() -> read(seen, firstA));
            reader.start();
            a = 1;
            b = 1;
        }

        private void read(Seen seen, boolean firstA) {
            if (firstA) {
                long x = a;
                seen.text = x + " " + b;
            } else {
                Integer y = b;
                seen.text = a + " " + y;
            }
        }
    }

    static String readsInTheOrderOfTheWrites() {
        Seen seen = new Seen();
        join(new Two(seen, true).reader);
        return seen.text;
    }

    static String readsInTheOtherOrder() {
        Seen seen = new Seen();
        join(new Two(seen, false).reader);
        return seen.text;
    }

    private static class ReadByAnotherClass {
        final Thread reader;
        final int v;

        ReadByAnotherClass(Seen seen) {
            reader =
                    new Thread(
                            new Runnable() {
                                @Override
                                public void run() {
                                    seen.text = "" + ReadByAnotherClass.this.v;
                                }
                            });
            reader.start();
            v = 1;
        }
    }

    private static class Immutable {
        final int v;

        Immutable(int v) {
            this.v = v;
        }
    }

    private static class Published {
        Immutable object;
    }

    /** Another class reads the field of an object that nobody else had before it was written. */
    static String publishedByARace() {
        Published shared = new Published();
        Thread writer = new Thread(() -> shared.object = new Immutable(1));
        writer.start();
        Immutable object = shared.object;
        String result = object == null ? "none" : "" + object.v;
        join(writer);
        return result;
    }

    static String readByAnotherClass() {
        Seen seen = new Seen();
        join(new ReadByAnotherClass(seen).reader);
        return seen.text;
    }

    private abstract static class Base {
        Thread reader;

        Base(Seen seen) {
            reader = new Thread(() -> seen.text = "" + value());
            reader.start();
        }

        abstract int value();
    }

    private static class Derived extends Base {
        final int v;

        Derived(Seen seen) {
            super(seen);
            v = 1;
        }

        @Override
        int value() {
            return v;
        }
    }

    static String superclassStartsThread() {
        Seen seen = new Seen();
        join(new Derived(seen).reader);
        return seen.text;
    }

    private static class Box {
        Stored stored;
    }

    private static class Stored {
        final int v;

        Stored(Box box) {
            box.stored = this;
            v = 1;
        }

        int v() {
            return v;
        }
    }

    static String isStoredElsewhere() {
        Seen seen = new Seen();
        Box box = new Box();
        Thread reader =
                new Thread(
                        () -> {
                            Stored stored = box.stored;
                            seen.text = stored == null ? "none" : "" + stored.v();
                        });
        reader.start();
        new Stored(box);
        join(reader);
        return seen.text;
    }

    private static class CallsOther {
        Thread reader;
        final int v;

        CallsOther(Seen seen) {
            this(seen, 1);
        }

        private CallsOther(Seen seen, int value) {
            begin(seen);
            v = value;
        }

        private void begin(Seen seen) {
            reader = new Thread(() -> seen.text = "" + v);
            reader.start();
        }
    }

    static String startsThreadInAMethod() {
        Seen seen = new Seen();
        join(new CallsOther(seen).reader);
        return seen.text;
    }

    private static class StartsLast {
        final int v;
        final Thread reader;

        StartsLast(Seen seen) {
            v = 1;
            reader = new Thread(() -> seen.text = "" + v());
            reader.start();
        }

        int v() {
            return v;
        }
    }

    static String startsThreadAtTheEnd() {
        Seen seen = new Seen();
        join(new StartsLast(seen).reader);
        return seen.text;
    }

    /** Its hashCode() reads its final fields, which are not reported. */
    private static final class Key {
        private final int a;
        private final String b;
        int uses;

        Key(int a, String b) {
            this.a = a;
            this.b = b;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key key && key.a == a && key.b.equals(b);
        }

        @Override
        public int hashCode() {
            return 31 * a + b.hashCode();
        }
    }

    private static final class RecordBox {
        Early early;
    }

    /** Its constructor puts the object into a box before it writes the component. */
    private record Early(int v, RecordBox box) {
        Early {
            box.early = this;
        }
    }

    /** A thread takes the record from the box and reads the component. */
    static String earlyRecord() {
        return ofEarlyRecord(early -> "" + early.v());
    }

    static String textOfAnEarlyRecord() {
        return ofEarlyRecord(Early::toString);
    }

    private static String ofEarlyRecord(Function<Early, String> read) {
        Seen seen = new Seen();
        RecordBox box = new RecordBox();
        Thread reader =
                new Thread(
                        () -> {
                            Early early = box.early;
                            seen.text = early == null ? "none" : read.apply(early);
                        });
        reader.start();
        new Early(1, box);
        join(reader);
        return seen.text;
    }

    /** The constructor of Throwable calls fillInStackTrace(), which starts a thread here. */
    private static final class Fails {
        final Seen seen = new Seen();
        Thread reader;

        /** An inner class: it has the outer object before the constructor of Throwable runs. */
        final class Failure extends RuntimeException {
            private final int code;

            Failure() {
                code = 7;
            }

            @Override
            public Throwable fillInStackTrace() {
                reader = new Thread(() -> seen.text = "" + code);
                reader.start();
                return this;
            }
        }
    }

    static String startsThreadInAThrowable() {
        Fails fails = new Fails();
        fails.new Failure();
        join(fails.reader);
        return fails.seen.text;
    }

    private abstract static class Node {
        final int id;

        Node(List<Node> all, int id) {
            all.add(this);
            this.id = id;
        }

        @Override
        public int hashCode() {
            return id;
        }
    }

    private static final class Leaf extends Node {
        int x;

        Leaf(List<Node> all) {
            super(all, 1);
        }
    }

    /** The inherited hashCode() reads a final field that is reported. */
    static String earlyWithInheritedHashCode() {
        Leaf leaf = new Leaf(new ArrayList<>());
        Thread writer = new Thread(() -> leaf.x = 1);
        writer.start();
        String result = leaf.x + " " + leaf.hashCode();
        join(writer);
        return result;
    }

    /** Another thread writes the final field of a shared object by reflection. */
    static String writtenByReflection() {
        Immutable object = new Immutable(1);
        Thread writer =
                new Thread(
                        () -> {
                            try {
                                Field field = Immutable.class.getDeclaredField("v");
                                field.setAccessible(true);
                                field.setInt(object, 2);
                            } catch (ReflectiveOperationException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        writer.start();
        String result = "" + object.v;
        join(writer);
        return result;
    }

    private static final class Saved implements Serializable {
        private static final long serialVersionUID = 1;

        final int v;

        Saved(int v) {
            this.v = v;
        }
    }

    private static final class OwnStream extends ObjectInputStream {
        OwnStream(InputStream in) throws IOException {
            super(in);
        }
    }

    /** Writes an object and reads it back, which writes its final field without a constructor. */
    static int deserialized(boolean ownStream) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ObjectOutputStream out = new ObjectOutputStream(bytes);
            out.writeObject(new Saved(5));
            out.close();
            InputStream in = new ByteArrayInputStream(bytes.toByteArray());
            if (ownStream) {
                OwnStream own = new OwnStream(in);
                return ((Saved) own.readObject()).v;
            }
            return ((Saved) new ObjectInputStream(in).readObject()).v;
        } catch (IOException | ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    static String immutableWithHashCode() {
        Seen seen = new Seen();
        Key key = new Key(1, "k");
        key.uses = 1;
        Thread reader = new Thread(() -> seen.text = key.a + key.b + key.uses);
        reader.start();
        join(reader);
        return seen.text;
    }

    /** A message whose constructor passes it to a method before the write. */
    private static final class EarlyNote implements MpMessage {
        private final int v;

        EarlyNote(int v) {
            pass(this);
            this.v = v;
        }

        private static void pass(Object note) {}

        int v() {
            return v;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof EarlyNote note && note.v == v;
        }

        @Override
        public int hashCode() {
            return v;
        }
    }

    private record Note(int v) implements MpMessage {}

    private static int valueOf(MpMessage message) {
        return message instanceof EarlyNote early ? early.v() : ((Note) message).v();
    }

    private static MpMessage note(boolean early, int v) {
        return early ? new EarlyNote(v) : new Note(v);
    }

    /** Two senders and a receive whose guard reads the final field of the messages. */
    static void messages(boolean early) {
        MpProcess.Handle receiver =
                MpProcess.spawn(
                        "receiver",
                        () -> {
                            Channel.recv(CommunicationModel.ASYN, m -> valueOf(m) > 1);
                            Channel.recv(CommunicationModel.ASYN);
                        });
        MpProcess.Handle sender =
                MpProcess.spawn(
                        "sender",
                        () ->
                                Channel.send(
                                        CommunicationModel.ASYN, receiver.tid(), note(early, 3)));
        Channel.send(CommunicationModel.ASYN, receiver.tid(), note(early, 1));
        Channel.send(CommunicationModel.ASYN, receiver.tid(), note(early, 2));
        sender.await();
        receiver.await();
    }
}
