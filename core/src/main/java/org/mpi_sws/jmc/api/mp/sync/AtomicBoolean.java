package org.mpi_sws.jmc.api.mp.sync;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.util.Objects;

/**
 * A {@code boolean} register as one hidden daemon process, with the operations of
 * {@link java.util.concurrent.atomic.AtomicBoolean} the models use. Each operation is one request and one reply, so
 * a caller's operations take effect in its program order, and the daemon's receive order is the order of all
 * operations: sequential consistency (no weak orderings; see the package description).
 *
 * <p>The daemon takes every request when it comes (an atomic has no state in which it refuses one). The object holds
 * only its daemon's id and model; create it inside the program, in the execution that uses it.
 */
public final class AtomicBoolean {

    static final int GET = 0;
    static final int SET = 1;
    static final int CAS = 2;
    static final int GET_AND_SET = 3;

    /** A request: {@code op} with operands {@code a}, {@code b}. */
    @Tag("SyncBoolOp")
    public record Op(Tid caller, int op, boolean a, boolean b) implements org.mpi_sws.jmc.mp.events.MpMessage {}

    /** The reply: the value read (the value before the operation) and, for a compare-and-set, whether it was set. */
    @Tag("SyncBoolReply")
    public record Reply(Tid from, boolean value, boolean ok) implements SyncReply {}

    private final CommunicationModel model;
    private final Tid daemon;

    private AtomicBoolean(CommunicationModel model, Tid daemon) {
        this.model = model;
        this.daemon = daemon;
    }

    /**
     * A register under {@code P2P}.
     *
     * @param initial the initial value
     * @return the register
     */
    public static AtomicBoolean create(boolean initial) {
        return create(CommunicationModel.P2P, initial);
    }

    /**
     * A register.
     *
     * @param model the communication model of its messages
     * @param initial the initial value
     * @return the register
     */
    public static AtomicBoolean create(CommunicationModel model, boolean initial) {
        Objects.requireNonNull(model, "model");
        return new AtomicBoolean(model, SyncCall.daemon(self -> () -> loop(model, self, initial)));
    }

    private Reply call(int op, boolean a, boolean b) {
        return SyncCall.call(model, daemon, new Op(MpProcess.self(), op, a, b), Reply.class);
    }

    /**
     * Reads the value.
     *
     * @return the value
     */
    public boolean get() {
        return call(GET, false, false).value();
    }

    /**
     * Writes the value.
     *
     * @param v the new value
     */
    public void set(boolean v) {
        call(SET, v, false);
    }

    /**
     * Sets {@code update} if the value is {@code expect}.
     *
     * @param expect the expected value
     * @param update the new value
     * @return whether it was set
     */
    public boolean compareAndSet(boolean expect, boolean update) {
        return call(CAS, expect, update).ok();
    }

    /**
     * Sets {@code update} if the value is {@code expect}, as {@code compareAndExchange}.
     *
     * @param expect the expected value
     * @param update the new value
     * @return the value read (equal to {@code expect} iff it was set)
     */
    public boolean compareAndExchange(boolean expect, boolean update) {
        return call(CAS, expect, update).value();
    }

    /**
     * Writes the value and returns the one it replaced.
     *
     * @param v the new value
     * @return the previous value
     */
    public boolean getAndSet(boolean v) {
        return call(GET_AND_SET, v, false).value();
    }

    /**
     * The daemon's id.
     *
     * @return the id
     */
    public Tid tid() {
        return daemon;
    }

    private static void loop(CommunicationModel model, Tid self, boolean initial) {
        boolean value = initial;
        while (true) {
            Op o = Channel.recv(model, Op.class);
            boolean old = value;
            boolean ok = true;
            if (o.op() == SET || o.op() == GET_AND_SET) {
                value = o.a();
            } else if (o.op() == CAS) {
                ok = value == o.a();
                if (ok) {
                    value = o.b();
                }
            } else if (o.op() != GET) {
                throw new IllegalStateException("AtomicBoolean: unknown operation " + o.op());
            }
            Channel.send(model, o.caller(), new Reply(self, old, ok));
        }
    }
}
