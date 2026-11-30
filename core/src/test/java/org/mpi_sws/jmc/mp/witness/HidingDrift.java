package org.mpi_sws.jmc.mp.witness;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hiding test fixture (P2P), a nondeterministic annotation: {@code a: send(b, A(1)) | b: recv(); nondet(2)}, where
 * b's receive alternates, from one iteration to the next, between the plain call and the call marked
 * {@code VISIBLE} (by default) or {@code INVISIBLE} (argument {@code invisible}); with {@code send} or
 * {@code sendinvisible} a's send alternates instead. The second iteration replays
 * the event under the other annotation: a nondeterminism failure. The counter is outside JMC's control on purpose.
 */
public final class HidingDrift implements MpProgram {
    @Tag("A") record A(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;
    private static final AtomicInteger CALLS = new AtomicInteger();
    private final Visibility other;
    private final boolean onSend;

    /** Creates the fixture without arguments. */
    public HidingDrift() {
        this(new String[0]);
    }

    /**
     * Creates the fixture.
     *
     * @param args see the class comment
     */
    public HidingDrift(String... args) {
        other = args.length == 1 && args[0].endsWith("invisible") ? Visibility.INVISIBLE : Visibility.VISIBLE;
        onSend = args.length == 1 && args[0].startsWith("send");
    }

    @Override
    public void run() {
        boolean annotated = CALLS.getAndIncrement() % 2 == 1;
        MpProcess.Handle b = MpProcess.spawn("b", () -> {
            if (annotated && !onSend) {
                Channel.recv(M, other, A.class);
            } else {
                Channel.recv(M, A.class);
            }
            Nondet.chooseIndex(2);
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            if (annotated && onSend) {
                Channel.send(M, other, b.tid(), new A(1));
            } else {
                Channel.send(M, b.tid(), new A(1));
            }
        });
        a.await();
        b.await();
    }

    @Override public String programName() { return "hiding-drift"; }
    @Override public String size() { return "1"; }
    @Override public CommunicationModel model() { return M; }
    @Override public List<String> rolesInSpawnOrder() { return List.of("b", "a"); }
    @Override public List<String> visibleRoles() { return List.of("a", "b"); }
}
