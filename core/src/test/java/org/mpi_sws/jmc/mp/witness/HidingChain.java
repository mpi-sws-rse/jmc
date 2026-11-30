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
 * Hiding test fixture (P2P), all roles visible: {@code a: send(c, A(0)); send(b, A(1)) invisible | b: recv() invisible;
 * send(c, A(3)) | c: recv(); recv()}. The hidden hop carries a's first send's causality to b's send, so b's send
 * counts a's {@code A(0)} through two hidden events. Two executions (c reads A(0) or A(3) first), two summaries.
 * With the argument {@code plain} the two hops are marked VISIBLE instead (the same graphs); with {@code hiddenC} c's
 * two receives are hidden too, so the receives that take Must's alternatives (forward and backward revisits) are
 * annotated: the same two graphs, one summary.
 */
public final class HidingChain implements MpProgram {
    @Tag("A") record A(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;
    private final boolean plain;
    private final boolean hiddenC;

    /** Creates the fixture without arguments. */
    public HidingChain() {
        this(new String[0]);
    }

    /**
     * Creates the fixture.
     *
     * @param args see the class comment
     */
    public HidingChain(String... args) {
        plain = args.length == 1 && args[0].equals("plain");
        hiddenC = args.length == 1 && args[0].equals("hiddenC");
    }

    private Visibility hidden() {
        return plain ? Visibility.VISIBLE : Visibility.INVISIBLE;
    }

    @Override
    public void run() {
        MpProcess.Handle c = MpProcess.spawn("c", () -> {
            Visibility v = hiddenC ? Visibility.INVISIBLE : Visibility.VISIBLE;
            Channel.recv(M, v, A.class);
            Channel.recv(M, v, A.class);
        });
        MpProcess.Handle b = MpProcess.spawn("b", () -> {
            Channel.recv(M, hidden(), A.class);
            Channel.send(M, c.tid(), new A(3));
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            Channel.send(M, c.tid(), new A(0));
            Channel.send(M, hidden(), b.tid(), new A(1));
        });
        a.await();
        b.await();
        c.await();
    }

    @Override public String programName() { return "hiding-chain"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("c", "b", "a"); }
    @Override public List<String> visibleRoles() { return List.of("a", "b", "c"); }
}
