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
 * A mutual-exclusion lock as one hidden daemon process (as TraceForge's {@code sync::Mutex}). {@link #lock()},
 * {@link #tryLock()} and {@link #unlock()} each send one request to the daemon and wait for its reply, so a
 * caller's operations take effect in its program order.
 *
 * <p><b>Default (any grant order).</b> The daemon's receive has a guard that depends on its state: while the lock
 * is free it takes {@code Lock}, {@code TryLock} and {@code Unlock}; while it is held, {@code TryLock} and
 * {@code Unlock} only. A {@code Lock} sent while the lock is held is not read until it is free, and then any pending
 * {@code Lock} may be granted. Under {@code must} a send is never offered to a receive whose guard rejects it, so
 * the interleavings of a {@code Lock} with the holder's {@code Unlock} are not explored: two threads that lock,
 * work and unlock give 2 executions, one per grant order.
 *
 * <p><b>{@code fifo}.</b> The daemon takes every request when it comes and grants waiting {@code Lock}s in the order
 * it took them (as {@code new ReentrantLock(true)}, or tokio's mutex). Every order in which it takes the requests is
 * explored, so this explores more executions (4 for the two threads above).
 *
 * <p>Not reentrant: a {@code lock()} by the holder is never granted (the holder blocks). {@code unlock()} by a
 * process that does not hold the lock throws {@link IllegalMonitorStateException}, as {@code ReentrantLock} does.
 * The object holds only its daemon's id and model; create it inside the program, in the execution that uses it
 * (a {@link Tid} is valid in one execution only). Its messages carry {@code Sync…} tags; a visible process's
 * requests and replies are in its exported word like any other message.
 */
public final class Mutex {

    /** A {@code lock()} request. */
    @Tag("SyncLock")
    public record Lock(Tid caller) implements MpMessage {}

    /** A {@code tryLock()} request. */
    @Tag("SyncTryLock")
    public record TryLock(Tid caller) implements MpMessage {}

    /** An {@code unlock()} request. */
    @Tag("SyncUnlock")
    public record Unlock(Tid caller) implements MpMessage {}

    /**
     * The daemon's reply: {@code ok} is the grant, the try's result, or whether the unlock was by the holder;
     * {@code ticket} is, for a grant, the position of the granted {@code Lock} among the {@code Lock}s the daemon has
     * taken (0 for the first), and -1 otherwise.
     */
    @Tag("SyncLockReply")
    public record Reply(Tid from, boolean ok, int ticket) implements SyncReply {}

    private final CommunicationModel model;
    private final Tid daemon;

    private Mutex(CommunicationModel model, Tid daemon) {
        this.model = model;
        this.daemon = daemon;
    }

    /**
     * A mutex under {@code P2P}, any grant order.
     *
     * @return the mutex
     */
    public static Mutex create() {
        return create(CommunicationModel.P2P, false);
    }

    /**
     * A mutex.
     *
     * @param model the communication model of its messages
     * @param fifo grant waiting {@code lock()}s in the order the daemon took them
     * @return the mutex
     */
    public static Mutex create(CommunicationModel model, boolean fifo) {
        Objects.requireNonNull(model, "model");
        return new Mutex(model, SyncCall.daemon(self -> fifo ? () -> fifoLoop(model, self) : () -> loop(model, self)));
    }

    /** Blocks until the lock is granted to the caller. */
    public void lock() {
        lockTicket();
    }

    /** {@link #lock()}, returning the grant's ticket (for tests of the grant order). */
    int lockTicket() {
        return SyncCall.call(model, daemon, new Lock(MpProcess.self()), Reply.class).ticket();
    }

    /**
     * Takes the lock if it is free.
     *
     * @return whether the caller now holds it
     */
    public boolean tryLock() {
        return SyncCall.call(model, daemon, new TryLock(MpProcess.self()), Reply.class).ok();
    }

    /**
     * Releases the lock.
     *
     * @throws IllegalMonitorStateException if the caller does not hold it
     */
    public void unlock() {
        if (!SyncCall.call(model, daemon, new Unlock(MpProcess.self()), Reply.class).ok()) {
            throw new IllegalMonitorStateException("unlock of a Mutex not held by the caller");
        }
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
        Tid holder = null;
        int taken = 0;
        while (true) {
            boolean free = holder == null;
            MpMessage m = Channel.recv(model,
                    x -> x instanceof TryLock || x instanceof Unlock || (free && x instanceof Lock));
            if (m instanceof Lock l) {
                holder = l.caller();
                Channel.send(model, l.caller(), new Reply(self, true, taken++));
            } else if (m instanceof TryLock t) {
                boolean ok = holder == null;
                if (ok) {
                    holder = t.caller();
                }
                Channel.send(model, t.caller(), new Reply(self, ok, -1));
            } else {
                Unlock u = (Unlock) m;
                boolean ok = u.caller().equals(holder);
                if (ok) {
                    holder = null;
                }
                Channel.send(model, u.caller(), new Reply(self, ok, -1));
            }
        }
    }

    private static void fifoLoop(CommunicationModel model, Tid self) {
        Tid holder = null;
        int taken = 0;
        ArrayDeque<Lock> waiting = new ArrayDeque<>();
        ArrayDeque<Integer> tickets = new ArrayDeque<>();
        while (true) {
            MpMessage m = Channel.recv(model, x -> x instanceof Lock || x instanceof TryLock || x instanceof Unlock);
            if (m instanceof Lock l) {
                if (holder == null) {
                    holder = l.caller();
                    Channel.send(model, l.caller(), new Reply(self, true, taken++));
                } else {
                    waiting.add(l);
                    tickets.add(taken++);
                }
            } else if (m instanceof TryLock t) {
                boolean ok = holder == null;
                if (ok) {
                    holder = t.caller();
                }
                Channel.send(model, t.caller(), new Reply(self, ok, -1));
            } else {
                Unlock u = (Unlock) m;
                boolean ok = u.caller().equals(holder);
                if (ok) {
                    Lock next = waiting.poll();
                    holder = next == null ? null : next.caller();
                    if (next != null) {
                        Channel.send(model, holder, new Reply(self, true, tickets.poll()));
                    }
                }
                Channel.send(model, u.caller(), new Reply(self, ok, -1));
            }
        }
    }
}
