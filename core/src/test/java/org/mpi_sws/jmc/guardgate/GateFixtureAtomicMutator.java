package org.mpi_sws.jmc.guardgate;

// GATE-FIXTURE jmc-concurrency
import java.util.concurrent.atomic.AtomicInteger;
import org.mpi_sws.jmc.api.mp.Channel;

/**
 * Planted fixture of the guard grep gate: a receive guard that updates a JDK atomic counter (the counter's type is
 * named only outside the guard). Never run.
 */
final class GateFixtureAtomicMutator {

    private static final AtomicInteger SEEN = new AtomicInteger();

    private GateFixtureAtomicMutator() {}

    static Object receive() {
        return Channel.recv(null, m -> SEEN.incrementAndGet() > 0);
    }
}
