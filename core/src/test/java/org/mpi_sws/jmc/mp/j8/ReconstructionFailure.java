package org.mpi_sws.jmc.mp.j8;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

/**
 * J8 normalisation-failure fixture (reconstruction failure, MustStrategy.mapTids catch, counting
 * mode): {@code Who}'s compact constructor works only while the program builds the message. The
 * strategy's reflective copy with the stable id is made later, so the constructor throws and the
 * sequential strategy keeps the original (runtime-numbered) payload. s sends Plain at nondet
 * index 0 (iteration 0, the root) and Who at index 1 (the one stack entry, item 0 at K = 1).
 */
public final class ReconstructionFailure implements Runnable {
    /** Set by the thread that builds the message, only while it does. */
    private static final ThreadLocal<Boolean> BUILDING = ThreadLocal.withInitial(() -> false);

    record Who(Tid t) implements MpMessage {
        Who {
            if (!BUILDING.get()) {
                throw new IllegalArgumentException("only the program can build Who");
            }
        }

        static Who of(Tid t) {
            BUILDING.set(true);
            try {
                return new Who(t);
            } finally {
                BUILDING.set(false);
            }
        }
    }

    record Plain(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;

    @Override
    public void run() {
        MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(M));
        MpProcess.Handle s = MpProcess.spawn("s", () -> Channel.send(M, r.tid(),
                Nondet.chooseIndex(2) == 0 ? new Plain(0) : Who.of(r.tid())));
        r.await();
        s.await();
    }
}
