package scala.collection.convert;

import java.util.stream.Stream;
import scala.collection.immutable.Vector;

/** What {@code scala.jdk.StreamConverters} adds to a collection. */
public class StreamExtensions$IterableHasSeqStream<A> {
    private final Vector<A> cc;

    public StreamExtensions$IterableHasSeqStream(Vector<A> cc) {
        this.cc = cc;
    }

    public Stream<A> asJavaSeqStream(StreamExtensions$StreamShape<A> shape) {
        return shape.mkStream(cc.stepper(), false);
    }
}
