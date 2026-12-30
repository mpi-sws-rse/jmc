package scala.collection.convert;

import java.util.stream.Stream;
import scala.collection.Stepper;

public interface StreamExtensions$StreamShape<A> {
    Stream<A> mkStream(Stepper<A> stepper, boolean parallel);
}
