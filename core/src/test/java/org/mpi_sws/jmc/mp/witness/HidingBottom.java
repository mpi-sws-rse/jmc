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
 * Hiding test fixture (P2P), receives of ⊥: {@code b: tryRecv(); tryRecv() invisible; send(a, A(5)) | a: recv()}.
 * Nothing is ever sent to b, so both tryRecv read ⊥: neither is in b's word, both stay in the graph. One execution:
 * {@code a = [?A(5)]}, {@code b = [!A(5)]}, counts {@code [1, 0]}.
 */
public final class HidingBottom implements MpProgram {
    @Tag("A") record A(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;

    @Override
    public void run() {
        MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.recv(M, A.class));
        MpProcess.Handle b = MpProcess.spawn("b", () -> {
            Channel.tryRecv(M);
            Channel.tryRecv(M, Visibility.INVISIBLE);
            Channel.send(M, a.tid(), new A(5));
        });
        a.await();
        b.await();
    }

    @Override public String programName() { return "hiding-bottom"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("a", "b"); }
    @Override public List<String> visibleRoles() { return List.of("a", "b"); }
}
