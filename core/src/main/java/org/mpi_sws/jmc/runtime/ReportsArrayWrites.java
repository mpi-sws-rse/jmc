package org.mpi_sws.jmc.runtime;

/**
 * A collection whose {@code toArray(T[])} reports its writes to the array itself, at the points of
 * its traversal at which the JDK's collection writes; see {@link JmcArrayMethods#toArray}.
 */
public interface ReportsArrayWrites {}
