package org.mpi_sws.jmc.mp.obligation;

import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * What the JVM has done with the classes of a program: whether their static initialisers have run, and with assertions
 * on or off. Nothing here initialises a class; the reflection of Java would.
 */
final class ClassState {

    /** The flag that the compiler makes for {@code assert}. */
    static final String FLAG = "$assertionsDisabled";

    private static final Unsafe UNSAFE = unsafe();

    /**
     * Classes whose static initialiser may have failed in this JVM, with the reason. The JVM never runs it again and
     * throws {@link NoClassDefFoundError} at each use, which the code of a process can hide.
     */
    private static final Map<Class<?>, String> UNUSABLE = Collections.synchronizedMap(new WeakHashMap<>());

    private ClassState() {}

    private static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** Whether the static initialiser of the class has ended without an exception; {@code false} in doubt. */
    @SuppressWarnings("deprecation")
    private static boolean isInitialised(Class<?> c) {
        try {
            return !UNSAFE.shouldBeInitialized(c);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /**
     * Why an {@code assert} of the class is not, or may not be, checked: its own flag, as the class was initialised.
     *
     * @return the reason; {@code null} if the class was initialised with assertions on, or not yet
     */
    @SuppressWarnings("deprecation")
    static String assertionsOff(Class<?> c) {
        try {
            Field flag = c.getDeclaredField(FLAG);
            return UNSAFE.getBoolean(UNSAFE.staticFieldBase(flag), UNSAFE.staticFieldOffset(flag))
                    ? "assertions were disabled when " + c.getName() + " was initialised, so an assert of it is not"
                            + " checked: run the JVM with -ea, or use JmcAssert.check" : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return "whether the assertions of " + c.getName() + " are checked cannot be read: " + e;
        }
    }

    /**
     * Notes the classes that are not initialised after a run in which a call was refused or a class could not be used.
     *
     * @param classes the classes of the program that have a static initialiser
     * @param why what happened
     */
    static void failedIn(Collection<Class<?>> classes, String why) {
        classes.stream().filter(c -> !isInitialised(c)).forEach(c -> UNUSABLE.putIfAbsent(c, why));
    }

    /** Why a program with these classes cannot be run in this JVM any more, or {@code null}. */
    static String unusable(Collection<Class<?>> classes) {
        for (Class<?> c : classes) {
            String why = UNUSABLE.get(c);
            if (why != null && isInitialised(c)) {
                UNUSABLE.remove(c);
            } else if (why != null) {
                return "the static initialiser of " + c.getName() + " may have failed earlier in this JVM, which then"
                        + " never runs it again; use a new JVM. What happened: " + why;
            }
        }
        return null;
    }
}
