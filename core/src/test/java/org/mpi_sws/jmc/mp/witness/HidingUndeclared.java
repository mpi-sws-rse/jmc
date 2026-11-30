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
 * Hiding test fixture (P2P): {@code m: send(a, A(1)) marked VISIBLE | a: recv()}, where m is not a visible role.
 * With the argument {@code invisible} the send is marked INVISIBLE instead (legal on any process); with
 * {@code visibleOnVisible} a marks its receive VISIBLE (legal: a is visible).
 */
public final class HidingUndeclared implements MpProgram {
    @Tag("A") record A(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;
    private final String mode;

    /** Creates the fixture without arguments. */
    public HidingUndeclared() {
        this(new String[0]);
    }

    /**
     * Creates the fixture.
     *
     * @param args see the class comment
     */
    public HidingUndeclared(String... args) {
        mode = args.length == 1 ? args[0] : "";
    }

    @Override
    public void run() {
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            if (mode.equals("visibleOnVisible")) {
                Channel.recv(M, Visibility.VISIBLE, A.class);
            } else {
                Channel.recv(M, A.class);
            }
        });
        MpProcess.Handle m = MpProcess.spawn("m", () -> {
            if (mode.isEmpty()) {
                Channel.send(M, Visibility.VISIBLE, a.tid(), new A(1));
            } else if (mode.equals("invisible")) {
                Channel.send(M, Visibility.INVISIBLE, a.tid(), new A(1));
            } else {
                Channel.send(M, a.tid(), new A(1));
            }
        });
        a.await();
        m.await();
    }

    @Override public String programName() { return "hiding-undeclared"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("a", "m"); }
    @Override public List<String> visibleRoles() { return List.of("a"); }
}
