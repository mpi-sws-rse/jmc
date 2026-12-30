package scala.collection.convert;

import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import scala.collection.Stepper;

/** Makes the stream of objects, as in Scala 2.13.16. */
public final class StreamExtensions$StreamShapeLowPriority1$$anon$4<A>
        implements StreamExtensions$StreamShape<A> {
    @Override
    public Stream<A> mkStream(Stepper<A> stepper, boolean parallel) {
        return StreamSupport.stream(stepper.spliterator(), parallel);
    }
}
