package com.example;

import java.util.ArrayList;
import java.util.List;
import scala.collection.convert.StreamExtensions$IterableHasSeqStream;
import scala.collection.convert.StreamExtensions$IterableNonGenericHasParStream;
import scala.collection.convert.StreamExtensions$StreamShape;
import scala.collection.convert.StreamExtensions$StreamShapeLowPriority1$$anon$4;
import scala.collection.immutable.Vector;

/** The programs of the test, each a class of its own. Their function for an element writes a field. */
public final class Programs {

    private static final int SIZE = 200;

    static final class Shared {
        String last;
    }

    /** Enough elements for the JDK to divide the work. */
    private static Vector<String> elements() {
        List<String> elements = new ArrayList<>();
        for (int i = 1; i <= SIZE; i++) {
            elements.add("e" + i);
        }
        return new Vector<>(elements);
    }

    private static StreamExtensions$StreamShape<String> shape() {
        return new StreamExtensions$StreamShapeLowPriority1$$anon$4<>();
    }

    public static final class ParStream implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            new StreamExtensions$IterableNonGenericHasParStream<>(elements())
                    .asJavaParStream(shape())
                    .forEach(element -> shared.last = element);
        }
    }

    public static final class SeqStream implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            new StreamExtensions$IterableHasSeqStream<>(elements())
                    .asJavaSeqStream(shape())
                    .forEach(element -> shared.last = element);
            if (!shared.last.equals("e" + SIZE)) {
                throw new AssertionError("expected " + SIZE + ", found " + shared.last);
            }
        }
    }
}
