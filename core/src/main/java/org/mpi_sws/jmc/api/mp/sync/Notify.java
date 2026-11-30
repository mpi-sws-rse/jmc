package org.mpi_sws.jmc.api.mp.sync;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.util.ArrayDeque;
import java.util.Objects;

/**
 * A notification with one permit, as tokio's {@code Notify} ({@code notify_one}, {@code notified}), as one hidden
 * daemon process that owns both the permit and the waiters, so there is no window in which a notification is
 * lost: {@link #notifyOne()} wakes the longest waiter (in the order the daemon took the waits), or, if none waits,
 * stores the permit (at most one; a second {@code notifyOne} without a wait in between changes nothing);
 * {@link #notified()} consumes a stored permit at once, or waits for a {@code notifyOne}.
 *
 * <p>Both calls wait for the daemon's reply ({@code notifyOne} for an acknowledgement after any wake-up has been
 * sent), so a caller's calls take effect in its program order. The object holds only its daemon's id and model;
 * create it inside the program, in the execution that uses it.
 */
public final class Notify {

    /** A {@code notifyOne()} request. */
    @Tag("SyncNotifyOne")
    public record NotifyOne(Tid caller) implements MpMessage {}

    /** A {@code notified()} request. */
    @Tag("SyncNotified")
    public record Notified(Tid caller) implements MpMessage {}

    /**
     * The daemon's reply: to a {@code notifyOne}, its acknowledgement ({@code ticket} -1); to a {@code notified}, the
     * wake-up, with {@code ticket} the position of that wait among the waits the daemon has taken (0 for the first).
     */
    @Tag("SyncNotifyReply")
    public record Reply(Tid from, int ticket) implements SyncReply {}

    private final CommunicationModel model;
    private final Tid daemon;

    private Notify(CommunicationModel model, Tid daemon) {
        this.model = model;
        this.daemon = daemon;
    }

    /**
     * A notification under {@code P2P}, without a permit.
     *
     * @return the notification
     */
    public static Notify create() {
        return create(CommunicationModel.P2P);
    }

    /**
     * A notification without a permit.
     *
     * @param model the communication model of its messages
     * @return the notification
     */
    public static Notify create(CommunicationModel model) {
        Objects.requireNonNull(model, "model");
        return new Notify(model, SyncCall.daemon(self -> () -> loop(model, self)));
    }

    /** Wakes the longest waiter, or stores the permit if none waits. */
    public void notifyOne() {
        SyncCall.call(model, daemon, new NotifyOne(MpProcess.self()), Reply.class);
    }

    /** Consumes the permit, or waits for a {@link #notifyOne()}. */
    public void notified() {
        notifiedTicket();
    }

    /** {@link #notified()}, returning the wait's ticket (for tests of the wake-up order). */
    int notifiedTicket() {
        return SyncCall.call(model, daemon, new Notified(MpProcess.self()), Reply.class).ticket();
    }

    /**
     * The daemon's id.
     *
     * @return the id
     */
    public Tid tid() {
        return daemon;
    }

    private static void loop(CommunicationModel model, Tid self) {
        boolean permit = false;
        int taken = 0;
        ArrayDeque<Tid> waiters = new ArrayDeque<>();
        ArrayDeque<Integer> tickets = new ArrayDeque<>();
        while (true) {
            MpMessage m = Channel.recv(model, x -> x instanceof NotifyOne || x instanceof Notified);
            if (m instanceof NotifyOne n) {
                Tid w = waiters.poll();
                if (w != null) {
                    Channel.send(model, w, new Reply(self, tickets.poll()));
                } else {
                    permit = true;
                }
                Channel.send(model, n.caller(), new Reply(self, -1));
            } else {
                Notified n = (Notified) m;
                if (permit) {
                    permit = false;
                    Channel.send(model, n.caller(), new Reply(self, taken++));
                } else {
                    waiters.add(n.caller());
                    tickets.add(taken++);
                }
            }
        }
    }
}
