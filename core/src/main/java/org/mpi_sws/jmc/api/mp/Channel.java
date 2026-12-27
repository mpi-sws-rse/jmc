package org.mpi_sws.jmc.api.mp;

import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValueAdapter;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.strategies.mp.ApiCallers;
import org.mpi_sws.jmc.strategies.mp.CallMarks;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * {@code send} and {@code recv} (Must paper §2.1): {@code send^M(t, v)} and the two flavours of
 * {@code recv^{M,β}(λx : e)} — blocking ({@code β = b}, {@link #recv}) and non-blocking
 * ({@code β = nb}, {@link #tryRecv}).
 *
 * <p>Each operation is one event reported to the runtime. A send reports
 * {@code MP_SEND_EVENT} and yields — it never blocks and needs no answer, but it is a scheduling
 * point. A receive reports {@code MP_RECV_REQUEST_EVENT} carrying its model, predicate and
 * blocking attribute, yields, and receives the strategy's answer through the yield: an
 * {@link MpDeliveryValue} naming the send read (or {@code ⊥} for a non-blocking receive), or — for
 * a blocking receive the strategy decides to block — a {@code HaltTaskException} that ends the task
 * for this iteration (Must's {@code B} label).
 *
 * <p><b>The predicate is evaluated by the strategy, not here.</b> Filtering candidates in this
 * class would collapse the choice to a single candidate, but which send a receive reads is the
 * strategy's choice. The predicate must be pure and deterministic: the strategy may evaluate it
 * many times, against many candidates, and again in a re-execution. So it must terminate, and no later action of a
 * process may depend on whether, when, how often, in which order or on which thread it was evaluated. It is evaluated
 * <em>inside the strategy</em>, on the thread of the requester or of a later sender, so it must
 * read only its argument and captured values that do not change any more: a guard that touches instrumented
 * shared state or calls any JMC API re-enters the runtime from inside the strategy, which may
 * detect it and fail the run. The safe idioms are record accessors on the message and constants
 * captured at the receive site.
 *
 * <p><b>The guard of a receive is a function of the message alone</b>, for fixed captured values. Guards may be
 * retained and reevaluated after their receive returns and across reexecution. Their captured inputs must remain
 * unchanged. Without this premise, executions may be missed even when no diagnostic is reported. A failure may also be
 * reported that no execution of the program has, so either verdict of a check can be wrong. For example, a guard
 * {@code m -> !seen.contains(id(m))} over a set {@code seen} that the process adds to later breaks the premise.
 * Capture a copy instead: {@code Set<Integer> before = Set.copyOf(seen)}. Not every Java predicate is a legal guard,
 * and a strategy that evaluates guards again detects some violations only: passing its checks does not establish
 * purity or stable captures.
 *
 * <p><b>A guard depends only on the message and its captured, unchanging values, and never calls the
 * runtime</b> (not even {@link MpProcess#self()}; capture the id at the receive site instead).
 * Under the {@code must} strategy a guard may run on the scheduler's own thread, where there is no
 * current task: a runtime call there throws. Must reports a guard that throws there, for whatever
 * reason, as a fault of the receiving process, and the run fails with a diagnostic that contains the
 * guard's exception.
 *
 * <p><b>What a receive throws is JMC control flow.</b> A {@code HaltTaskException} (this task is
 * blocked for the iteration) or a {@code HaltExecutionException} (the strategy detected a fault)
 * thrown by {@link #recv} or {@link #tryRecv} must propagate: catching it — a
 * {@code catch (RuntimeException e)} around a receive — turns a blocked task into one that runs on,
 * and a detected fault into one the checker hears about only at the end of the iteration (the
 * strategy re-raises a fault the checker did not record). Catch nothing broader than your own
 * message types around message-passing calls.
 *
 * <p>This class has no static state and no static initializer: all communication state is held by
 * the strategy.
 */
public final class Channel {

    private Channel() {}

    /**
     * {@code send^M(dst, value)}: sends from the current task to {@code dst} under {@code model}.
     * Never blocks.
     *
     * @param model the communication model of this send
     * @param dst the destination process
     * @param value the message (an immutable value; see {@link MpMessage})
     */
    public static void send(CommunicationModel model, Tid dst, MpMessage value) {
        send(model, Annotation.DEFAULT, dst, value);
    }

    /**
     * {@link #send(CommunicationModel, Tid, MpMessage)} with an explicit {@link Visibility}.
     *
     * @param model the communication model of this send
     * @param visibility whether the send is observed in the summaries
     * @param dst the destination process
     * @param value the message (an immutable value; see {@link MpMessage})
     */
    public static void send(CommunicationModel model, Visibility visibility, Tid dst, MpMessage value) {
        ApiCallers.note();
        Objects.requireNonNull(visibility, "visibility");
        send(model, annotation(visibility), dst, value);
    }

    private static void send(CommunicationModel model, Annotation annotation, Tid dst, MpMessage value) {
        CallMarks caller = ApiCall.enter("send");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(dst, "dst");
        Objects.requireNonNull(value, "value");
        MpThread.exitIfStale();
        JmcRuntime.updateEvent(ApiCall.event(
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.MP_SEND_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("model", model)
                        .param("dst", dst)
                        .param("value", value)
                        .param("annotation", annotation)
                        .build()));
        Object answer = JmcRuntime.yield();
        MpThread.exitIfStale();
        MpThread.confirm(caller, answer);
        MpThread.exitCall(caller);
    }

    /**
     * {@code recv^M()}: blocking receive of any message under {@code model}.
     *
     * @param model the model
     * @return the message read
     */
    public static MpMessage recv(CommunicationModel model) {
        return recv(model, m -> true);
    }

    /**
     * {@code recv^M(λx : e)}: blocking selective receive.
     *
     * @param model the model
     * @param guard the predicate {@code λx : e}; pure and deterministic
     * @return the message read
     */
    public static MpMessage recv(CommunicationModel model, Predicate<MpMessage> guard) {
        return recv(model, Annotation.DEFAULT, guard);
    }

    /**
     * {@link #recv(CommunicationModel)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @return the message read
     */
    public static MpMessage recv(CommunicationModel model, Visibility visibility) {
        return recv(model, visibility, m -> true);
    }

    /**
     * {@link #recv(CommunicationModel, Predicate)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @param guard the predicate {@code λx : e}; pure and deterministic
     * @return the message read
     */
    public static MpMessage recv(CommunicationModel model, Visibility visibility, Predicate<MpMessage> guard) {
        ApiCallers.note();
        Objects.requireNonNull(visibility, "visibility");
        return recv(model, annotation(visibility), guard);
    }

    /**
     * {@link #recv(CommunicationModel, Class)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @param type the expected message class
     * @param <T> the message type
     * @return the message read
     */
    public static <T extends MpMessage> T recv(CommunicationModel model, Visibility visibility, Class<T> type) {
        return type.cast(recv(model, visibility, type::isInstance));
    }

    /**
     * {@link #recv(CommunicationModel, Class, Predicate)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @param type the expected message class
     * @param guard the predicate over instances of {@code type}
     * @param <T> the message type
     * @return the message read
     */
    public static <T extends MpMessage> T recv(
            CommunicationModel model, Visibility visibility, Class<T> type, Predicate<T> guard) {
        return type.cast(recv(model, visibility, m -> type.isInstance(m) && guard.test(type.cast(m))));
    }

    private static MpMessage recv(CommunicationModel model, Annotation annotation, Predicate<MpMessage> guard) {
        CallMarks caller = ApiCall.enter("recv");
        MpDeliveryValue d = request(caller, model, guard, true, annotation);
        if (d.isBottom()) {
            throw new IllegalStateException(
                    "contract violation: the strategy answered ⊥ to a blocking receive");
        }
        MpMessage value = d.value();
        MpThread.exitCall(caller);
        return value;
    }

    /**
     * Typed convenience: blocking receive of an instance of {@code type}.
     *
     * @param model the model
     * @param type the expected message class
     * @param <T> the message type
     * @return the message read
     */
    public static <T extends MpMessage> T recv(CommunicationModel model, Class<T> type) {
        return type.cast(recv(model, type::isInstance));
    }

    /**
     * Typed convenience: blocking selective receive of an instance of {@code type} satisfying
     * {@code guard}.
     *
     * @param model the model
     * @param type the expected message class
     * @param guard the predicate over instances of {@code type}
     * @param <T> the message type
     * @return the message read
     */
    public static <T extends MpMessage> T recv(
            CommunicationModel model, Class<T> type, Predicate<T> guard) {
        return type.cast(recv(model, m -> type.isInstance(m) && guard.test(type.cast(m))));
    }

    /**
     * {@code recv^{M,nb}()}: non-blocking receive; {@link Optional#empty()} is the {@code ⊥} case,
     * which the strategy may choose whether or not a message is pending (Must §2.3.2).
     *
     * @param model the model
     * @return the message, or empty for {@code ⊥}
     */
    public static Optional<MpMessage> tryRecv(CommunicationModel model) {
        return tryRecv(model, m -> true);
    }

    /**
     * {@code recv^{M,nb}(λx : e)}: non-blocking selective receive.
     *
     * @param model the model
     * @param guard the predicate; pure and deterministic
     * @return the message, or empty for {@code ⊥}
     */
    public static Optional<MpMessage> tryRecv(CommunicationModel model, Predicate<MpMessage> guard) {
        return tryRecv(model, Annotation.DEFAULT, guard);
    }

    /**
     * {@link #tryRecv(CommunicationModel)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries (a receive reading
     *     {@code ⊥} is never observed)
     * @return the message, or empty for {@code ⊥}
     */
    public static Optional<MpMessage> tryRecv(CommunicationModel model, Visibility visibility) {
        return tryRecv(model, visibility, m -> true);
    }

    /**
     * {@link #tryRecv(CommunicationModel, Predicate)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @param guard the predicate; pure and deterministic
     * @return the message, or empty for {@code ⊥}
     */
    public static Optional<MpMessage> tryRecv(
            CommunicationModel model, Visibility visibility, Predicate<MpMessage> guard) {
        ApiCallers.note();
        Objects.requireNonNull(visibility, "visibility");
        return tryRecv(model, annotation(visibility), guard);
    }

    /**
     * {@link #tryRecv(CommunicationModel, Class)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @param type the expected message class
     * @param <T> the message type
     * @return the message, or empty for {@code ⊥}
     */
    public static <T extends MpMessage> Optional<T> tryRecv(
            CommunicationModel model, Visibility visibility, Class<T> type) {
        return tryRecv(model, visibility, type::isInstance).map(type::cast);
    }

    /**
     * {@link #tryRecv(CommunicationModel, Class, Predicate)} with an explicit {@link Visibility}.
     *
     * @param model the model
     * @param visibility whether the receive is observed in the summaries
     * @param type the expected message class
     * @param guard the predicate over instances of {@code type}
     * @param <T> the message type
     * @return the message, or empty for {@code ⊥}
     */
    public static <T extends MpMessage> Optional<T> tryRecv(
            CommunicationModel model, Visibility visibility, Class<T> type, Predicate<T> guard) {
        return tryRecv(model, visibility, m -> type.isInstance(m) && guard.test(type.cast(m))).map(type::cast);
    }

    private static Optional<MpMessage> tryRecv(
            CommunicationModel model, Annotation annotation, Predicate<MpMessage> guard) {
        CallMarks caller = ApiCall.enter("tryRecv");
        MpDeliveryValue d = request(caller, model, guard, false, annotation);
        Optional<MpMessage> value = d.isBottom() ? Optional.empty() : Optional.of(d.value());
        MpThread.exitCall(caller);
        return value;
    }

    private static Annotation annotation(Visibility visibility) {
        return visibility == Visibility.VISIBLE ? Annotation.VISIBLE : Annotation.INVISIBLE;
    }

    /**
     * Typed convenience: non-blocking receive of an instance of {@code type}.
     *
     * @param model the model
     * @param type the expected message class
     * @param <T> the message type
     * @return the message, or empty for {@code ⊥}
     */
    public static <T extends MpMessage> Optional<T> tryRecv(CommunicationModel model, Class<T> type) {
        return tryRecv(model, type::isInstance).map(type::cast);
    }

    /**
     * Typed convenience: non-blocking selective receive of an instance of {@code type} satisfying
     * {@code guard}.
     *
     * @param model the model
     * @param type the expected message class
     * @param guard the predicate over instances of {@code type}
     * @param <T> the message type
     * @return the message, or empty for {@code ⊥}
     */
    public static <T extends MpMessage> Optional<T> tryRecv(
            CommunicationModel model, Class<T> type, Predicate<T> guard) {
        return tryRecv(model, m -> type.isInstance(m) && guard.test(type.cast(m))).map(type::cast);
    }

    /**
     * Emits a receive request, yields, and unwraps the strategy's answer; an answer of an
     * unexpected kind fails loudly.
     *
     * @param caller what {@link ApiCall#enter} returned: the marks of the calling task, whose call is open
     * @param model the communication model
     * @param guard the receive predicate
     * @param blocking whether the receive is blocking
     * @param annotation the receive's visibility, recorded before it reads
     * @return the delivery chosen by the strategy, possibly {@code ⊥} for a non-blocking receive
     * @throws HaltExecutionException if the strategy answers with a fault it detected elsewhere
     * @throws JmcUnsupportedEventException if the strategy does not answer with a delivery
     */
    private static MpDeliveryValue request(
            CallMarks caller, CommunicationModel model, Predicate<MpMessage> guard, boolean blocking,
            Annotation annotation) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(guard, "guard");
        MpThread.exitIfStale();
        JmcRuntimeEvent request =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("model", model)
                        .param("guard", guard)
                        .param("blocking", blocking)
                        .param("annotation", annotation)
                        .build();
        MpThread.exitIfStale();
        Object answer = JmcRuntime.updateEventAndYield(ApiCall.event(request));
        // A process woken because its iteration was reset gets null here: end it silently .
        MpThread.exitIfStale();
        MpThread.confirm(caller, answer);
        if (answer instanceof MpFaultValue f) {
            // The strategy detected a fault elsewhere and chose this task to report it.
            throw HaltExecutionException.error(f.message());
        }
        if (!(answer instanceof MpDeliveryValue d)) {
            throw new JmcUnsupportedEventException(
                    JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT,
                    "the configured strategy (no MpDeliveryValue came back; got " + answer + ")");
        }
        if (!d.isBottom() && d.value() instanceof MpDeliveryValueAdapter.ReplayPlaceholder) {
            throw new JmcUnsupportedEventException(
                    JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT,
                    "replay (a recorded delivery reached the task unresolved; the replaying strategy "
                            + "must substitute the message from its own buffers)");
        }
        return d;
    }
}
