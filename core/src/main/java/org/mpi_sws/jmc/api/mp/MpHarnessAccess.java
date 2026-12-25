package org.mpi_sws.jmc.api.mp;

/**
 * Read access for a strategy to what the harness knows about the calling process. The answer comes from the process
 * that the calling thread has claimed ({@link MpThread#run()}), never from an event or from the runtime's current task
 * (item R3 of the review list of DESIGN-A 10.4). It can only read, so it cannot harm a run that it is public.
 * Not for programs: one that reads the iteration number is not a function of its answers.
 */
public final class MpHarnessAccess {

    private MpHarnessAccess() {}

    /** How the body of a process ended. */
    public enum BodyEnd {
        /** The body was not entered, or a call of JMC's API in it did not complete normally. */
        TOOL,
        /** The exit of a thread whose iteration is over; never reported by an end event. */
        LEFTOVER,
        /** A control-flow exception of JMC, a {@code VirtualMachineError}, or a forged leftover exit. */
        CONTROL,
        /** Another throwable: the program's own. */
        THREW,
        /** No throwable. */
        RETURNED
    }

    /**
     * The process claimed by the calling thread.
     *
     * @return a copy of its state, or {@code null} if the thread has claimed no process
     */
    public static Snapshot current() {
        MpThread t = MpThread.current();
        return t == null ? null : t.snapshot();
    }

    /**
     * An immutable copy of the state of a process. No record: its {@code toString} must not format {@link #thrown()}.
     */
    public static final class Snapshot {
        private final long taskId;
        private final long iteration;
        private final boolean callOpen;
        private final boolean callFailed;
        private final BodyEnd end;
        private final Throwable thrown;

        Snapshot(long taskId, long iteration, boolean callOpen, boolean callFailed, BodyEnd end, Throwable thrown) {
            this.taskId = taskId;
            this.iteration = iteration;
            this.callOpen = callOpen;
            this.callFailed = callFailed;
            this.end = end;
            this.thrown = thrown;
        }

        /** The task id of the process. */
        public long taskId() {
            return taskId;
        }

        /** The iteration in which the process was created ({@code TrustedFailures.iteration()}). */
        public long iteration() {
            return iteration;
        }

        /** Whether a call of the API has begun and has not completed normally. */
        public boolean callOpen() {
            return callOpen;
        }

        /** Whether a call ever began after one that had not completed normally. */
        public boolean callFailed() {
            return callFailed;
        }

        /** How the body ended, or {@code null} while it runs. */
        public BodyEnd end() {
            return end;
        }

        /** What the body threw, or {@code null}. No method of it that a program can override may be called. */
        public Throwable thrown() {
            return thrown;
        }

        @Override
        public String toString() {
            return "Snapshot of process " + taskId;
        }
    }
}
