package org.mpi_sws.jmc.uninstrumented;

/** An enum outside the packages that the agent instruments, with a field that is not final. */
public enum LibraryMode {
    ONE;

    public int uses;
}
