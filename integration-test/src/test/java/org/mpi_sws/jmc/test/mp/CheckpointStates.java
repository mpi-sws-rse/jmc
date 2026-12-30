package org.mpi_sws.jmc.test.mp;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/**
 * The checkpoint calls of the instrumented shared-memory programs. Not instrumented, so that the only events a call
 * could add to a program are those of {@code MpProcess.checkpoint} itself.
 */
@JmcIgnoreInstrumentation
public final class CheckpointStates {

    private static final List<Object> STATES = Arrays.asList(null, new State(1, "a"), Tid.of(2L), new Hostile(),
            IntStream.range(0, 200_000).boxed().toList());

    private CheckpointStates() {}

    /** An ordinary state. */
    @JmcIgnoreInstrumentation
    record State(int round, String name) {}

    /** A state whose {@code equals} and {@code hashCode} throw. */
    @JmcIgnoreInstrumentation
    static final class Hostile {
        @Override
        public boolean equals(Object o) {
            throw new IllegalStateException("equals of a declared state was called");
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException("hashCode of a declared state was called");
        }
    }

    /**
     * One checkpoint position: declares {@code null}, a record, a {@code Tid}, a state with throwing methods and a
     * huge one, or nothing.
     *
     * @param on whether to call
     */
    public static void at(boolean on) {
        if (on) {
            for (Object state : STATES) {
                MpProcess.checkpoint(state);
            }
        }
    }
}
