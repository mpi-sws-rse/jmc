package org.mpi_sws.jmc.api.mp;

/** Package access for the lifecycle tests ({@code org.mpi_sws.jmc.mp.cutoff}): the process object of the caller. */
public final class LifecycleAccess {

    private LifecycleAccess() {}

    /** The process that the calling thread is mapped to, or null. */
    public static MpThread current() {
        return MpThread.current();
    }

    /** The mark of the calling process: a call has begun and has not returned normally. */
    public static boolean callOpen() {
        return MpThread.current().callOpen();
    }

    /** The mark of the calling process: a call began while an earlier one was open. */
    public static boolean callFailed() {
        return MpThread.current().callFailed();
    }

    /** Whether process bodies run on virtual threads. */
    public static boolean virtualThreads() {
        return MpThread.virtualThreads();
    }
}
