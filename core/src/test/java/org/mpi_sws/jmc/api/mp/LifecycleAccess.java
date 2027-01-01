package org.mpi_sws.jmc.api.mp;

import java.lang.reflect.Field;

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

    /** The process object of a process that was created and not started; the program itself cannot get it. */
    public static MpThread threadOf(MpProcess.Pending pending) {
        try {
            Field thread = MpProcess.Pending.class.getDeclaredField("thread");
            thread.setAccessible(true);
            return (MpThread) thread.get(pending);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("MpProcess.Pending has no field thread", e);
        }
    }

    /** Runs the code on the thread of each process after its harness has ended; null for none. */
    public static void afterHarness(Runnable code) {
        MpThread.afterHarnessForTesting = code;
    }

    /** Whether process bodies run on virtual threads. */
    public static boolean virtualThreads() {
        return MpThread.virtualThreads();
    }
}
