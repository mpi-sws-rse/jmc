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
 * Hiding test fixture (P2P), causality through a hidden event and a spawn edge: {@code a: send(c, A(0)); send(c, A(1))
 * invisible; start daemon d | d: send(b, A(7)) | c: recv(); recv() invisible | b: recv()}. b's receive counts a's
 * {@code A(0)}: po to the hidden send, po to the daemon's creation, the spawn edge, d's send, rf. One execution:
 * {@code a = [!A(0)]}, {@code b = [?A(7)]}, {@code c = [?A(0)]}, counts {@code [0, 0, 1, 0, 1, 0]}. (The export
 * shape rules allow only main to await, and main's joins are its last events, so no join edge can order two visible
 * events.)
 */
public final class HidingSpawn implements MpProgram {
    @Tag("A") record A(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;

    @Override
    public void run() {
        MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.recv(M, A.class));
        MpProcess.Handle c = MpProcess.spawn("c", () -> {
            Channel.recv(M, A.class);
            Channel.recv(M, Visibility.INVISIBLE, A.class);
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            Channel.send(M, c.tid(), new A(0));
            Channel.send(M, Visibility.INVISIBLE, c.tid(), new A(1));
            MpProcess.Pending d = MpProcess.createDaemon();
            d.start(() -> Channel.send(M, b.tid(), new A(7)));
        });
        a.await();
        b.await();
        c.await();
    }

    @Override public String programName() { return "hiding-spawn"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("b", "c", "a"); }
    @Override public List<String> visibleRoles() { return List.of("a", "b", "c"); }
}
