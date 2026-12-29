package org.mpi_sws.jmc.uninstrumented;

import java.util.Collection;
import java.util.List;

/** A library that makes parallel streams of a collection of the program. */
public final class ParallelStreams {

    private ParallelStreams() {}

    public static void forEach(Collection<?> elements) {
        elements.stream().parallel().forEach(element -> {});
    }

    public static List<?> sorted(Collection<?> elements) {
        return elements.stream().parallel().sorted().toList();
    }
}
