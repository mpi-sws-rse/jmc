package org.mpi_sws.jmc.mp.cutoff;

import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.BAD;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.obs;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.ThreadExit;

import java.io.PrintStream;
import java.io.PrintWriter;

/**
 * Throwables whose methods misbehave. DESIGN-A 4.5, "Trusted termination": before the latch only a null test,
 * {@code instanceof}, {@code Class.isInstance} and {@code getClass().getName()} are applied to the throwable, and no
 * method of a user object is called for the verdict. So every call of a method below is a violation; it is noted first,
 * then it misbehaves.
 */
final class HostileThrowables {

    private HostileThrowables() {}

    enum Mode { THROWS, LOOPS, SENDS, NULL }

    record Late(int n) implements MpMessage {}

    /** Notes the call, then throws, loops, raises an event, or returns (for a null result). */
    static void misbehave(Mode mode, String method) {
        obs(BAD + "called-" + method);
        switch (mode) {
            case THROWS -> throw new IllegalStateException("hostile " + method);
            case LOOPS -> LifecycleObs.loopForever();
            case SENDS -> Channel.send(CommunicationModel.ASYN, Tid.of(2), new Late(1));
            default -> { }
        }
    }

    /** An assertion failure: of a declared kind by default. */
    static class HostileAssertion extends AssertionError {
        private static final long serialVersionUID = 1L;
        private final transient Mode mode;

        HostileAssertion(Mode mode) {
            this.mode = mode;
        }

        @Override
        public String getMessage() {
            misbehave(mode, "getMessage");
            return null;
        }

        @Override
        public String getLocalizedMessage() {
            misbehave(mode, "getLocalizedMessage");
            return null;
        }

        @Override
        public String toString() {
            misbehave(mode, "toString");
            return null;
        }

        @Override
        public synchronized Throwable getCause() {
            misbehave(mode, "getCause");
            return null;
        }

        @Override
        public StackTraceElement[] getStackTrace() {
            misbehave(mode, "getStackTrace");
            return null;
        }

        @Override
        public void printStackTrace(PrintStream s) {
            misbehave(mode, "printStackTrace");
        }

        @Override
        public void printStackTrace(PrintWriter s) {
            misbehave(mode, "printStackTrace");
        }

        @Override
        public boolean equals(Object o) {
            misbehave(mode, "equals");
            return false;
        }

        @Override
        public int hashCode() {
            misbehave(mode, "hashCode");
            return 0;
        }
    }

    /** An exception of no declared kind. */
    static final class HostileState extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        private final transient Mode mode;

        HostileState(Mode mode) {
            this.mode = mode;
        }

        @Override
        public String getMessage() {
            misbehave(mode, "getMessage");
            return null;
        }

        @Override
        public String toString() {
            misbehave(mode, "toString");
            return null;
        }

        @Override
        public synchronized Throwable getCause() {
            misbehave(mode, "getCause");
            return null;
        }
    }

    /** A subclass of the engine's re-execution signal. */
    static final class HostileHalt extends HaltExecutionException {
        private static final long serialVersionUID = 1L;
        private final transient Mode mode;

        HostileHalt(Mode mode) {
            super(Type.REEXECTION_NEEDED, "forged");
            this.mode = mode;
        }

        @Override
        public boolean isReexecutionNeeded() {
            misbehave(mode, "isReexecutionNeeded");
            return false;
        }

        @Override
        public Type getType() {
            misbehave(mode, "getType");
            return null;
        }

        @Override
        public String getMessage() {
            misbehave(mode, "getMessage");
            return null;
        }
    }

    /** A subclass of the engine's signal for a blocked task. */
    static final class HostileBlocked extends HaltTaskException {
        private static final long serialVersionUID = 1L;
        private final transient Mode mode;

        HostileBlocked(Mode mode) {
            super(2L, Type.BLOCKED);
            this.mode = mode;
        }

        @Override
        public boolean isBlocked() {
            misbehave(mode, "isBlocked");
            return false;
        }

        @Override
        public String getMessage() {
            misbehave(mode, "getMessage");
            return null;
        }
    }

    /** A forged exit of a leftover thread. */
    static final class ForgedExit extends Error implements ThreadExit {
        private static final long serialVersionUID = 1L;
    }

    /** An assertion failure that carries the marker of a leftover's exit. */
    static final class ForgedExitAssertion extends AssertionError implements ThreadExit {
        private static final long serialVersionUID = 1L;
    }
}
