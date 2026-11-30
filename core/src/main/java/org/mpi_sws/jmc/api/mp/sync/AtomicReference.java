package org.mpi_sws.jmc.api.mp.sync;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.util.Objects;

/**
 * A reference register as one hidden daemon process, with the operations of
 * {@link java.util.concurrent.atomic.AtomicReference} the models use. Each operation is one request and one reply, so
 * a caller's operations take effect in its program order, and the daemon's receive order is the order of all
 * operations: sequential consistency (no weak orderings; see the package description).
 *
 * <p>Values are {@link MpMessage}s, immutable and compared by value, so a compare-and-set compares with
 * {@code Objects.equals}, not identity ({@code null} is allowed).
 *
 * <p>The daemon takes every request when it comes (an atomic has no state in which it refuses one). The object holds
 * only its daemon's id and model; create it inside the program, in the execution that uses it.
 */
public final class AtomicReference<T extends MpMessage> {

    static final int GET = 0;
    static final int SET = 1;
    static final int CAS = 2;
    static final int GET_AND_SET = 3;

    /** A request: {@code op} with operands {@code a}, {@code b}. */
    @Tag("SyncRefOp")
    public record Op(Tid caller, int op, MpMessage a, MpMessage b) implements MpMessage {}

    /** The reply: the value read (the value before the operation) and, for a compare-and-set, whether it was set. */
    @Tag("SyncRefReply")
    public record Reply(Tid from, MpMessage value, boolean ok) implements SyncReply {}

    private final CommunicationModel model;
    private final Tid daemon;

    private AtomicReference(CommunicationModel model, Tid daemon) {
        this.model = model;
        this.daemon = daemon;
    }

    /**
     * A register under {@code P2P}.
     *
     * @param initial the initial value, or {@code null}
     * @param <T> the value type
     * @return the register
     */
    public static <T extends MpMessage> AtomicReference<T> create(T initial) {
        return create(CommunicationModel.P2P, initial);
    }

    /**
     * A register.
     *
     * @param model the communication model of its messages
     * @param initial the initial value, or {@code null}
     * @param <T> the value type
     * @return the register
     */
    public static <T extends MpMessage> AtomicReference<T> create(CommunicationModel model, T initial) {
        Objects.requireNonNull(model, "model");
        return new AtomicReference<>(model, SyncCall.daemon(self -> () -> loop(model, self, initial)));
    }

    private Reply call(int op, MpMessage a, MpMessage b) {
        return SyncCall.call(model, daemon, new Op(MpProcess.self(), op, a, b), Reply.class);
    }

    /**
     * Reads the value.
     *
     * @return the value
     */
    @SuppressWarnings("unchecked")
    public T get() {
        return (T) call(GET, null, null).value();
    }

    /**
     * Writes the value.
     *
     * @param v the new value
     */
    public void set(T v) {
        call(SET, v, null);
    }

    /**
     * Sets {@code update} if the value is {@code expect}.
     *
     * @param expect the expected value
     * @param update the new value
     * @return whether it was set
     */
    public boolean compareAndSet(T expect, T update) {
        return call(CAS, expect, update).ok();
    }

    /**
     * Sets {@code update} if the value is {@code expect}, as {@code compareAndExchange}.
     *
     * @param expect the expected value
     * @param update the new value
     * @return the value read (equal to {@code expect} iff it was set)
     */
    @SuppressWarnings("unchecked")
    public T compareAndExchange(T expect, T update) {
        return (T) call(CAS, expect, update).value();
    }

    /**
     * Writes the value and returns the one it replaced.
     *
     * @param v the new value
     * @return the previous value
     */
    @SuppressWarnings("unchecked")
    public T getAndSet(T v) {
        return (T) call(GET_AND_SET, v, null).value();
    }

    /**
     * The daemon's id.
     *
     * @return the id
     */
    public Tid tid() {
        return daemon;
    }

    private static void loop(CommunicationModel model, Tid self, MpMessage initial) {
        MpMessage value = initial;
        while (true) {
            Op o = Channel.recv(model, Op.class);
            MpMessage old = value;
            boolean ok = true;
            if (o.op() == SET || o.op() == GET_AND_SET) {
                value = o.a();
            } else if (o.op() == CAS) {
                ok = Objects.equals(value, o.a());
                if (ok) {
                    value = o.b();
                }
            } else if (o.op() != GET) {
                throw new IllegalStateException("AtomicReference: unknown operation " + o.op());
            }
            Channel.send(model, o.caller(), new Reply(self, old, ok));
        }
    }
}
