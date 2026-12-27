package org.mpi_sws.jmc.strategies.trust;

import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.StaticFields;

/**
 * Identifies a shared-memory location accessed by an instrumented read or write.
 *
 * <p>A location is the pair (owning object instance, field name). Its {@link #hashCode()} combines
 * the identity of the instance (for a static field: the name of the class; for a monitor: its
 * number) with the field name. The value is fixed within one run of the program; across runs a
 * guided replay maps the locations of the new run to those of the graph. {@link LocationStore}
 * maps that hash to the compact integer location id stored on {@link Event}s, so that accesses to
 * the "same" variable alias to the same location in the execution graph.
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
     * Returns a hash combining the identity of the instance (for a static field: the name of
     * the class; for a monitor: its number) and the field name. This value is what {@link
     * LocationStore} keys location ids on.
     *
     * @return the location hash.
     */
    @Override
    public int hashCode() {
        // A class name stands for the class whose static field is accessed, and a number for a
        // monitor: both are compared by value. Every other object is itself: its own hashCode()
        // is code of the program, which can depend on its contents and must not run inside the
        // strategy.
        int owner =
                instance instanceof String || instance instanceof Integer
                        ? instance.hashCode()
                        : System.identityHashCode(instance);
        return (owner + param).hashCode();
    }
}
