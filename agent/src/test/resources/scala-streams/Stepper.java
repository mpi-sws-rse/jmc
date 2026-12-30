package scala.collection;

import java.util.Spliterator;

public interface Stepper<A> {
    Spliterator<A> spliterator();
}
