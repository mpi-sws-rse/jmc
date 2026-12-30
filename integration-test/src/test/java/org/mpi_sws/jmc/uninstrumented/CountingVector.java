package org.mpi_sws.jmc.uninstrumented;

import java.util.Vector;

/** A vector of a library that overrides {@code addElement}. */
public class CountingVector extends Vector<Integer> {

    private int added;

    @Override
    public synchronized void addElement(Integer element) {
        added++;
        super.addElement(element);
    }
}
