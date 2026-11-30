package org.mpi_sws.jmc.api.mp.sync;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.util.Objects;

/**
 * An {@code int} register as one hidden daemon process, with the operations of
 * {@link java.util.concurrent.atomic.AtomicInteger} the models use. Each operation is one request and one reply, so
 * a caller's operations take effect in its program order, and the daemon's receive order is the order of all
 * operations: sequential consistency (no weak orderings; see the package description).
 *
 * <p>The daemon takes every request when it comes (an atomic has no state in which it refuses one). The object holds
 * only its daemon's id and model; create it inside the program, in the execution that uses it.
 */
public final class AtomicInteger {

    static final int GET = 0;
    static final int SET = 1;
    static final int CAS = 2;
    static final int GET_AND_SET = 3;
    static final int GET_AND_ADD = 4;

    /** A request: {@code op} with operands {@code a}, {@code b}. */
    @Tag("SyncIntOp")
    public record Op(Tid caller, int op, int a, int b) implements org.mpi_sws.jmc.mp.events.MpMessage {}

    /** The reply: the value read (the value before the operation) and, for a compare-and-set, whether it was set. */
    @Tag("SyncIntReply")
    public record Reply(Tid from, int value, boolean ok) implements SyncReply {}

    private final CommunicationModel model;
    private final Tid daemon;

    private AtomicInteger(CommunicationModel model, Tid daemon) {
        this.model = model;
        this.daemon = daemon;
    }

    /**
     * A register under {@code P2P}.
     *
     * @param initial the initial value
     * @return the register
     */
    public static AtomicInteger create(int initial) {
        return create(CommunicationModel.P2P, initial);
    }

    /**
     * A register.
     *
     * @param model the communication model of its messages
     * @param initial the initial value
     * @return the register
     */
    public static AtomicInteger create(CommunicationModel model, int initial) {
        Objects.requireNonNull(model, "model");
        return new AtomicInteger(model, SyncCall.daemon(self -> () -> loop(model, self, initial)));
    }

    private Reply call(int op, int a, int b) {
        return SyncCall.call(model, daemon, new Op(MpProcess.self(), op, a, b), Reply.class);
    }

    /**
     * Reads the value.
     *
     * @return the value
     */
    public int get() {
        return call(GET, 0, 0).value();
    }

    /**
     * Writes the value.
     *
     * @param v the new value
     */
    public void set(int v) {
        call(SET, v, 0);
    }

    /**
     * Sets {@code update} if the value is {@code expect}.
     *
     * @param expect the expected value
     * @param update the new value
     * @return whether it was set
     */
    public boolean compareAndSet(int expect, int update) {
        return call(CAS, expect, update).ok();
    }

    /**
     * Sets {@code update} if the value is {@code expect}, as {@code compareAndExchange}.
     *
     * @param expect the expected value
     * @param update the new value
     * @return the value read (equal to {@code expect} iff it was set)
     */
    public int compareAndExchange(int expect, int update) {
        return call(CAS, expect, update).value();
    }

    /**
     * Writes the value and returns the one it replaced.
     *
     * @param v the new value
     * @return the previous value
     */
    public int getAndSet(int v) {
        return call(GET_AND_SET, v, 0).value();
    }

    /**
     * Adds {@code delta}.
     *
     * @param delta the amount added
     * @return the previous value
     */
    public int getAndAdd(int delta) {
        return call(GET_AND_ADD, delta, 0).value();
    }

    /**
     * Adds one.
     *
     * @return the previous value
     */
    public int getAndIncrement() {
        return getAndAdd(1);
    }

    /**
     * The daemon's id.
     *
     * @return the id
     */
    public Tid tid() {
        return daemon;
    }

    private static void loop(CommunicationModel model, Tid self, int initial) {
        int value = initial;
        while (true) {
            Op o = Channel.recv(model, Op.class);
            int old = value;
            boolean ok = true;
            if (o.op() == SET || o.op() == GET_AND_SET) {
                value = o.a();
            } else if (o.op() == CAS) {
                ok = value == o.a();
                if (ok) {
                    value = o.b();
                }
            } else if (o.op() == GET_AND_ADD) {
                value = value + o.a();
            } else if (o.op() != GET) {
                throw new IllegalStateException("AtomicInteger: unknown operation " + o.op());
            }
            Channel.send(model, o.caller(), new Reply(self, old, ok));
        }
    }
}
