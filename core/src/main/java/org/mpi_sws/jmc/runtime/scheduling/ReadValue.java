package org.mpi_sws.jmc.runtime.scheduling;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;

/**
 * The value a scheduling strategy supplies for a field read.
 *
 * <p>A strategy that resumes a task standing after a field read with a {@code ReadValue} makes
 * the read take the wrapped value instead of the value in memory. This has an effect only in
 * classes instrumented with the agent option {@code readValues}. The wrapped value is the boxed
 * value for a field of primitive type and may be {@code null} for a field of reference type.
 */
public class ReadValue extends SchedulingChoiceValue {

    /** The value the read takes. */
    private final Object value;

    /**
     * Constructs a value for a field read.
     *
     * @param value the value the read takes; boxed if the field has a primitive type
     */
    public ReadValue(Object value) {
        this.value = value;
    }

    /**
     * Returns the value the read takes.
     *
     * @return the wrapped value, possibly {@code null}
     */
    public Object asObject() {
        return value;
    }

    /**
     * Serializes the value for reports: a number, boolean or character as such, any other
     * object by its class name and identity hash code.
     *
     * @return the JSON representation of the value
     */
    @Override
    public JsonElement toJson() {
        if (value == null) {
            return JsonNull.INSTANCE;
        }
        if (value instanceof Number) {
            return new JsonPrimitive((Number) value);
        }
        if (value instanceof Boolean) {
            return new JsonPrimitive((Boolean) value);
        }
        if (value instanceof Character) {
            return new JsonPrimitive((Character) value);
        }
        return new JsonPrimitive(
                value.getClass().getName() + "@" + System.identityHashCode(value));
    }

    /**
     * Returns the type tag for read values.
     *
     * @return the string {@code "read"}
     */
    @Override
    public String type() {
        return "read";
    }
}
