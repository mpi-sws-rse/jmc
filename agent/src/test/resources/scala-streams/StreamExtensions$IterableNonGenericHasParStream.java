package scala.collection.convert;

import java.util.stream.Stream;
import scala.collection.immutable.Vector;

/** What {@code scala.jdk.StreamConverters} adds to a collection. */
public class StreamExtensions$IterableNonGenericHasParStream<A> {
    private final Vector<A> c;

    public StreamExtensions$IterableNonGenericHasParStream(Vector<A> c) {
        this.c = c;
    }

    public Stream<A> asJavaParStream(StreamExtensions$StreamShape<A> shape) {
        return shape.mkStream(c.stepper(), true);
    }
}
