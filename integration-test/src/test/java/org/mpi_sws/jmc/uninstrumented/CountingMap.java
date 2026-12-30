package org.mpi_sws.jmc.uninstrumented;

import java.util.concurrent.ConcurrentHashMap;

/** A map of a library that overrides {@code put}. */
public class CountingMap extends ConcurrentHashMap<Integer, Integer> {

    private int puts;

    @Override
    public Integer put(Integer key, Integer value) {
        puts++;
        return super.put(key, value);
    }
}
