package org.mpi_sws.jmc.strategies.trust;

import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.StaticFields;

/**
 * Identifies a shared-memory location accessed by an instrumented read or write.
 *
 * <p>A location is the pair (owning object instance, field name). Its {@link #hashCode()} combines
 * the instance's identity hash with the field name, for the estimators that look at one
 * execution. For {@code trust}, {@link LocationStore} gives each location a number instead.
 */
public class Location {
    /** The object whose field is being accessed (the class owner for static fields). */
    Object instance;
    /** The name of the field being accessed. */
    String param;

    /**
     * Creates a location for the given instance and field name.
     *
     * @param instance the owning object (or class owner for static fields).
     * @param param the field name.
     */
    public Location(Object instance, String param) {
        this.instance = instance;
        this.param = param;
    }

    /**
     * Builds a {@code Location} from a runtime read/write event.
     *
     * <p>Uses the event's {@code instance} parameter, falling back to the declaring class
     * and the type for static field accesses, together with the field {@code name}.
     *
     * @param runtimeEvent the runtime event describing the access.
     * @return the corresponding location.
     */
    public static Location fromRuntimeEvent(JmcRuntimeEvent runtimeEvent) {
        Object instance = runtimeEvent.getParam("instance");
        String param = runtimeEvent.getParam("name");
        if (instance == null) {
            // An access without an object is taken as one to a static field, named by the class
            // that declares it and by its type.
            instance = runtimeEvent.getParam("owner");
            if (instance instanceof String owner && param != null
                    && runtimeEvent.getParam("descriptor") instanceof String descriptor) {
                instance = StaticFields.declaringClass(owner, param, descriptor) + " " + descriptor;
            }
        }
        return new Location(instance, param);
    }

    /**
     * Returns a hash combining the identity hash of the instance and the field name. The {@code
     * hashCode()} of the program is not asked: it can access fields itself, and equal objects are
     * different locations.
     *
     * @return the location hash.
     */
    @Override
    public int hashCode() {
        int object = isName(instance) ? instance.hashCode() : System.identityHashCode(instance);
        return (object + param).hashCode();
    }

    /** Whether the instance only names something: the class of a static field, or a monitor. */
    static boolean isName(Object instance) {
        return instance instanceof String || instance instanceof Integer;
    }
}
