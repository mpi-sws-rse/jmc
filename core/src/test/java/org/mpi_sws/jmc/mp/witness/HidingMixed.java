package org.mpi_sws.jmc.mp.witness;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.util.List;

/**
 * Hiding test fixture (P2P), mixed delivery: {@code b: recv(); recv() invisible | a: send(b, A(1)) invisible;
 * send(b, A(2))}. The visible receive reads the hidden send, the hidden receive the visible send. b is spawned first,
 * so its first (visible) receive parks and is woken. One execution: {@code a = [!A(2)]},
 * {@code b = [?A(1)]}, counts {@code [0, 0]}.
 */
public final class HidingMixed implements MpProgram {
    @Tag("A") record A(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;

    @Override
    public void run() {
        MpProcess.Handle b = MpProcess.spawn("b", () -> {
            Channel.recv(M, A.class);
            Channel.recv(M, Visibility.INVISIBLE, A.class);
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            Channel.send(M, Visibility.INVISIBLE, b.tid(), new A(1));
            Channel.send(M, b.tid(), new A(2));
        });
        a.await();
        b.await();
    }

    @Override public String programName() { return "hiding-mixed"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("b", "a"); }
    @Override public List<String> visibleRoles() { return List.of("a", "b"); }
}
