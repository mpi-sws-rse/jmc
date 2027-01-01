package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Kept;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;

/**
 * Library code that is not instrumented and makes the first use of the class {@link Kept} by
 * reflection or through a handle, so that no instruction here names a static field of it.
 */
public class KeptUser {

    private static final String FIELD = "value";

    private KeptUser() {}

    /**
     * Calls the static method by reflection.
     *
     * @return four
     */
    public static int invokeMethod() {
        try {
            return (Integer) Kept.class.getMethod("read").invoke(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Makes an object by reflection.
     *
     * @return four, a number of its own
     */
    public static int newInstance() {
        try {
            Kept.class.getConstructor().newInstance();
            return 4;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Calls the static method through a method handle.
     *
     * @return four
     */
    public static int invokeHandle() {
        try {
            MethodHandle read =
                    MethodHandles.lookup()
                            .findStatic(Kept.class, "read", MethodType.methodType(int.class));
            return (int) read.invokeExact();
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads the static field by reflection.
     *
     * @return four
     */
    public static int getField() {
        try {
            return Kept.class.getField(FIELD).getInt(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes the static field by reflection and then reads it with the static method.
     *
     * @return five
     */
    public static int setField() {
        try {
            Kept.class.getField(FIELD).setInt(null, 5);
            return Kept.read();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads the static field through a method handle.
     *
     * @return four
     */
    public static int getByHandle() {
        try {
            MethodHandle getter =
                    MethodHandles.lookup().findStaticGetter(Kept.class, FIELD, int.class);
            return (int) getter.invokeExact();
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Reads the static field through a variable handle.
     *
     * @return four
     */
    public static int getByVarHandle() {
        try {
            VarHandle handle =
                    MethodHandles.lookup().findStaticVarHandle(Kept.class, FIELD, int.class);
            return (int) handle.get();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Initializes the class by its name.
     *
     * @return four, a number of its own
     */
    public static int forName() {
        try {
            Class.forName("org.mpi_sws.jmcagentfixtures.heirs.Kept");
            return 4;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
