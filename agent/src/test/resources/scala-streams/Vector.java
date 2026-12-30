package scala.collection.immutable;

import java.util.List;
import scala.collection.Stepper;

/** A collection; its elements are in a list of the JDK that does not change. */
public final class Vector<A> {
    private final List<A> elements;

    public Vector(List<A> elements) {
        this.elements = List.copyOf(elements);
    }

    public Stepper<A> stepper() {
        return elements::spliterator;
    }
}
