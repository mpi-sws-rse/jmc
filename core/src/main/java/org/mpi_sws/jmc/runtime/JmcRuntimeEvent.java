package org.mpi_sws.jmc.runtime;

import java.util.HashMap;
import java.util.Map;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

/**
 * Represents an event that occurs during the execution of an instrumented program.
 *
 * <p>An event marks an interesting point in a task's execution at which a scheduling decision can
 * be made (e.g. thread start/finish, lock acquire/release, field read/write, wait/notify). Events
 * are typically reported to the runtime via {@link JmcRuntime#updateEvent(JmcRuntimeEvent)} just
 * before a {@link JmcRuntime#yield()} and are forwarded to the scheduling strategy.
 *
 * <p>Each event carries a {@link Type}, the ID of the originating task, and an arbitrary map of
 * parameters. Instances are usually built with the fluent {@link Builder}.
 */
public class JmcRuntimeEvent {


    /** The type of the event. */
    private Type type;
    /** The ID of the task that generated the event. */
    private Long taskId;
    /** The additional parameters of the event, keyed by name. */
    private Map<String, Object> params;

    /**
     * Constructs a new runtime event with the specified type, task ID, and parameters.
     *
     * @param type   the type of the event
     * @param taskId the ID of the task that generated the event
     * @param params the parameters of the event
     */
    public JmcRuntimeEvent(Type type, Long taskId, Map<String, Object> params) {
        this.type = type;
        this.taskId = taskId;
        this.params = params;
    }

    /**
     * Constructs a new runtime event with the specified type and task ID.
     *
     * <p>The parameters of the event are initialized to an empty map.
     *
     * @param type   the type of the event
     * @param taskId the ID of the task that generated the event
     */
    public JmcRuntimeEvent(Type type, Long taskId) {
        this.type = type;
        this.taskId = taskId;
        this.params = new HashMap<>();
    }

    /**
     * Returns the type of the event.
     *
     * @return the type of the event
     */
    public Type getType() {
        return type;
    }

    /**
     * Returns the ID of the task that generated the event.
     *
     * @return the ID of the task that generated the event
     */
    public Long getTaskId() {
        return taskId;
    }

    /**
     * Returns the parameters of the event.
     *
     * @return the parameters of the event
     */
    public Map<String, Object> getParams() {
        return params;
    }

    /**
     * Sets the type of the event.
     *
     * @param type the type of the event
     */
    public void setType(Type type) {
        this.type = type;
    }

    /**
     * Sets the ID of the task that generated the event.
     *
     * @param taskId the ID of the task that generated the event
     */
    public void setTaskId(Long taskId) {
        this.taskId = taskId;
    }

    /**
     * Sets the parameters of the event.
     *
     * @param params the parameters of the event
     */
    public void setParams(Map<String, Object> params) {
        this.params = params;
    }

    /**
     * Sets the value of the parameter with the specified key.
     *
     * @param key   the key of the parameter
     * @param value the value of the parameter
     */
    public void setParam(String key, Object value) {
        params.put(key, value);
    }

    /**
     * Returns the value of the parameter with the specified key, cast to the caller's expected type.
     *
     * <p>The cast is unchecked; a {@link ClassCastException} may be thrown at the call site if the
     * stored value is not of the expected type.
     *
     * @param <T> the expected type of the parameter value
     * @param key the key of the parameter
     * @return the value of the parameter, or {@code null} if no such parameter exists
     */
    public <T> T getParam(String key) {
        return (T) params.get(key);
    }

    public boolean isLockAcquired() {
        return type == Type.LOCK_ACQUIRED_EVENT;
    }

    public boolean isLockRelease() {
        return type == Type.LOCK_RELEASE_EVENT;
    }

    public boolean isLocked() {
        return type == Type.IS_LOCKED_EVENT;
    }

    public boolean isLockOwner() {
        return type == Type.IS_LOCK_OWNER_EVENT;
    }

    /**
     * Renders the parameter map into a human-readable string for {@link #toString()}.
     *
     * <p>Strings, numbers and the like are written as such, a constant of an enum as its name, a
     * symbolic value of JMC as its short text, every other object as its class and its identity.
     *
     * @param params the parameter map to render (may be {@code null})
     * @return a comma-separated string of the parameter values, or an empty string if {@code null}
     */
    private String paramToString(Map<String, Object> params) {
        if (params == null) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> entry : params.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append(", ");
            }
            sb.append(textOf(entry.getValue()));
        }
        return sb.toString();
    }

    /**
     * The text of a value for the log. No method of the program is called: a {@code toString()} or a {@code
     * hashCode()} that accesses a field would report an event, whose text calls it again.
     */
    private static String textOf(Object o) {
        if (o == null
                || o instanceof String
                || o instanceof Boolean
                || o instanceof Character
                || o instanceof Number && o.getClass().getClassLoader() == null) {
            return String.valueOf(o);
        }
        if (o instanceof Enum<?> constant) {
            // Not its toString(), which a program can define.
            return constant.name();
        }
        if (o instanceof SymBool || o instanceof SymInt) {
            // Final classes of JMC. Their short text is bounded and calls no method of the program.
            return o.toString();
        }
        return o.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(o));
    }

    /**
     * Returns a human-readable representation of this event, including its type, task ID, and
     * rendered parameters. Used for debug logging of events.
     *
     * @return a string representation of this event
     */
    @Override
    public String toString() {
        return "RuntimeEvent{" + "type=" + type + ", taskId=" + taskId + ", params=" + paramToString(params) + '}';
    }

    /**
     * A builder for constructing a {@link JmcRuntimeEvent} object.
     */
    public static class Builder {
        /** The event type to build with. */
        private Type type;
        /** The originating task ID to build with. */
        private Long taskId;
        /** The accumulated event parameters; lazily created by {@link #param(String, Object)}. */
        private Map<String, Object> params;

        /**
         * Sets the type of the event.
         *
         * @param type the type of the event
         * @return this builder, for chaining
         */
        public Builder type(Type type) {
            this.type = type;
            return this;
        }

        /**
         * Sets the ID of the task that generated the event.
         *
         * @param taskId the ID of the originating task
         * @return this builder, for chaining
         */
        public Builder taskId(Long taskId) {
            this.taskId = taskId;
            return this;
        }

        /**
         * Sets the full parameter map of the event, replacing any parameters added so far.
         *
         * @param params the parameter map
         * @return this builder, for chaining
         */
        public Builder params(Map<String, Object> params) {
            this.params = params;
            return this;
        }

        /**
         * Adds a single parameter to the event, creating the parameter map if necessary.
         *
         * @param key the parameter key
         * @param value the parameter value
         * @return this builder, for chaining
         */
        public Builder param(String key, Object value) {
            if (params == null) {
                params = new HashMap<>();
            }
            params.put(key, value);
            return this;
        }

        /**
         * Builds the {@link JmcRuntimeEvent} from the configured type, task ID, and parameters.
         *
         * @return a new {@link JmcRuntimeEvent} instance
         */
        public JmcRuntimeEvent build() {
            return new JmcRuntimeEvent(type, taskId, params);
        }
    }

    /**
     * Enum representing the different types of runtime events that can occur.
     *
     * <p>Each event type corresponds to a specific action or occurrence in the program's execution,
     * such as thread creation, locking, reading, writing, and more.
     */
    // TODO :: Refactor this enum
    public enum Type {
        // Thread creation and termination events
        START_EVENT,
        FINISH_EVENT,
        HALT_EVENT,

        // Thread join events
        JOIN_REQUEST_EVENT,
        JOIN_COMPLETE_EVENT,

        // Thread park and un-park events
        PARK_EVENT,
        UNPARK_EVENT,

        // Monitor events
        ENTER_MONITOR_EVENT,
        EXIT_MONITOR_EVENT,

        // Lock events
        UNFAIR_BLOCKING_LOCK_ACQUIRE_EVENT,
        UNFAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT,
        FAIR_BLOCKING_LOCK_ACQUIRE_EVENT,
        FAIR_NONBLOCKING_LOCK_ACQUIRE_EVENT,
        LOCK_ACQUIRED_EVENT,
        LOCK_RELEASE_EVENT,
        IS_LOCKED_EVENT,
        IS_LOCK_OWNER_EVENT,

        // Read and write events
        READ_EVENT,
        WRITE_EVENT,
        CAS_EVENT,

        // Message sending and receiving events
        SEND_EVENT,
        RECV_EVENT,
        RECV_BLOCKING_EVENT,

        // Symbolic arithmetic execution
        SYMB_ARTH_EVENT,

        // Related to futures
        FUTURE_START_EVENT,
        GET_FUTURE_EVENT,
        FUTURE_EXCEPTION_EVENT,
        FUTURE_SET_EVENT,

        TAKE_WORK_QUEUE,
        CON_ASSUME_EVENT,
        SYM_ASSUME_EVENT,
        ASSUME_BLOCKED_EVENT,

        WAIT_EVENT,
        WAKEUP_EVENT,
        NOTIFY_EVENT,
        NOTIFY_ALL_EVENT,

        // Task events when using an executor
        TASK_ASSIGNED_EVENT,
        THREAD_POOL_CREATED,
        TASK_CREATED_EVENT,

        // Reactive Event (Events that require information from the strategy, upto the strategy to
        // deal with it)
        REACTIVE_EVENT_RANDOM_VALUE,

        // Related to assertions in the code
        ASSUME_EVENT,
        ASSERT_EVENT,

        SYMBOLIC_EVENT,
        SYMB_ASSUME_EVENT,
        SYMB_ASSERT_EVENT,

        // Static Initialization Event
        START_STATIC_INIT_EVENT,
        END_STATIC_INIT_EVENT,

        //Executor tracking event
        EXECUTOR_SHUTDOWN_EVENT,

        // Events of the message-passing API (org.mpi_sws.jmc.api.mp), answered by strategies that
        // implement org.mpi_sws.jmc.strategies.mp.MpAwareStrategy.
        // Not to be confused with SEND_EVENT / RECV_EVENT / RECV_BLOCKING_EVENT above, which are
        // unused constants.
        /**
         * A message was sent. Parameters: {@code model}, {@code dst}, {@code value}. The event is
         * reported and the sending task then yields; the strategy returns no answer.
         */
        MP_SEND_EVENT,
        /**
         * A receive requests a message. Parameters: {@code model}, {@code guard}, {@code blocking}.
         * The strategy answers with an {@code MpDeliveryValue} (a pending send, or "no message"
         * for a non-blocking receive), or blocks the task. If the main task is parked after the
         * strategy detected a fault, it answers with an {@code MpFaultValue}, which the API
         * converts into a {@link HaltExecutionException}.
         */
        MP_RECV_REQUEST_EVENT,
        /**
         * A finite nondeterministic choice. Parameter: {@code optionCount} (at least 1). Answered
         * with an index in [0, optionCount) as a {@code PrimitiveValue}. The options themselves are
         * not carried in the event: their order is fixed by the caller, and index 0 denotes the
         * first (smallest) option.
         */
        ND_EVENT,
        /**
         * A process's {@code JmcAssert.check} failed (raised before the {@code AssertionError} is thrown). Param
         * {@code message}: the error's message. A strategy that summarises failed assertions records the process; any
         * other ignores the event.
         */
        MP_ASSERT_FAILED_EVENT,
        /**
         * A process declared its state ({@code MpProcess.checkpoint}). Parameter: {@code state}, the declared state
         * in a {@code org.mpi_sws.jmc.strategies.mp.DeclaredState}, so that formatting the event does not call the
         * state's {@code toString}. Reported without a yield, and only to a strategy that implements
         * {@code org.mpi_sws.jmc.strategies.mp.CheckpointAware} and uses checkpoints; the strategy returns no answer.
         */
        MP_CHECKPOINT_EVENT,
        /**
         * A branch on a symbolic condition ({@code api.mp.Symbolic}). Parameter: {@code formula}, the condition, a
         * {@code org.mpi_sws.jmc.mp.symbolic.SymBool} that is not a constant. To be answered with the outcome, a
         * boolean {@code PrimitiveValue}; a strategy that does not support it must refuse it. Not to be confused with
         * SYMBOLIC_EVENT and the SYMB_ events above, which belong to {@code api.symbolic}.
         */
        MP_CONSTRAINT_EVENT,
    }
}
