package org.mpi_sws.jmc.runtime;

/**
 * Test-only access to the runtime's task manager for tests outside this package: a wake of a parked task off its
 * turn, as the shutdown interrupt or a late resume would make it.
 */
public final class RuntimeTestAccess {

    private RuntimeTestAccess() {}

    /**
     * Completes the future of a parked task with {@code null}, as {@link TaskManager#resume(Long)} does.
     *
     * @param taskId the task
     * @return {@code true} if the task was parked and is now woken
     */
    public static boolean wake(long taskId) {
        try {
            JmcRuntime.taskManagerForTest().resume(taskId);
            return true;
        } catch (TaskNotExists e) {
            return false;
        }
    }

    /** Takes the calling thread out of the wait before the next execution, for a test that keeps it until then. */
    public static void keepCallerIntoTheNextExecution() {
        StartedThreads.forgetCaller();
    }

    /**
     * Sets how long the end of a check waits for the threads it has released.
     *
     * @param millis the new limit in milliseconds
     * @return the limit before
     */
    public static long setThreadWaitMillis(long millis) {
        long before = StartedThreads.waitMillis();
        StartedThreads.setWaitMillis(millis);
        return before;
    }
}
