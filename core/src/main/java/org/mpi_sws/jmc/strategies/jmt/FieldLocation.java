package org.mpi_sws.jmc.strategies.jmt;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * A shared memory location: an instance field of an object, or a static field of a class.
 *
 * <p>Two locations are equal if they name the same field of the same object (compared by
 * identity) or the same static field. The location also knows whether the field is declared
 * {@code volatile}.
 */
final class FieldLocation {

    /** The object, or {@code null} for a static field. */
    private final Object instance;

    /** The internal name of the class that declares the field. */
    private final String owner;

    /** The field name. */
    private final String name;

    /** The field, resolved lazily; {@code null} until {@link #field()} is called. */
    private Field field;

    FieldLocation(Object instance, String owner, String name) {
        this.instance = instance;
        this.owner = owner;
        this.name = name;
    }

    /** The object, or {@code null} for a static field. */
    Object instance() {
        return instance;
    }

    /** The name of the field, qualified by the class that declares it. */
    String fieldName() {
        return owner.replace('/', '.') + "." + name;
    }

    /** Whether the field is static. */
    boolean isStatic() {
        return instance == null;
    }

    /** The prefix of the internal names of the classes that stand for the atomic classes. */
    private static final String ATOMIC = "org/mpi_sws/jmc/api/util/concurrent/JmcAtomic";

    /**
     * Whether the field is declared {@code volatile}, or holds the value of an object that
     * stands for an atomic object (the value of an atomic object is a volatile field).
     */
    boolean isVolatile() {
        return owner.startsWith(ATOMIC) && name.equals("value")
                || Modifier.isVolatile(field().getModifiers());
    }

    /**
     * Reads the current value of the field from memory.
     *
     * @return the value, boxed if the field has a primitive type
     */
    Object load() {
        try {
            return field().get(instance);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("cannot read " + this, e);
        }
    }

    /**
     * Resolves the field by reflection. The class named by the owner is looked up among the
     * superclasses of the object, or, for a static field, loaded with the context class loader
     * of the calling thread; the field is then looked up in it and its superclasses and
     * interfaces, as the Java virtual machine resolves a field reference.
     */
    private Field field() {
        if (field != null) {
            return field;
        }
        String className = owner.replace('/', '.');
        Class<?> start = null;
        if (instance != null) {
            for (Class<?> c = instance.getClass(); c != null; c = c.getSuperclass()) {
                if (c.getName().equals(className)) {
                    start = c;
                    break;
                }
            }
        }
        try {
            if (start == null) {
                start =
                        Class.forName(
                                className, false, Thread.currentThread().getContextClassLoader());
            }
            field = find(start);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("cannot resolve " + this, e);
        }
        if (field == null) {
            throw new IllegalStateException("cannot resolve " + this);
        }
        field.setAccessible(true);
        return field;
    }

    private Field find(Class<?> c) {
        if (c == null) {
            return null;
        }
        try {
            return c.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            for (Class<?> i : c.getInterfaces()) {
                Field f = find(i);
                if (f != null) {
                    return f;
                }
            }
            return find(c.getSuperclass());
        }
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof FieldLocation)) {
            return false;
        }
        FieldLocation other = (FieldLocation) o;
        return instance == other.instance
                && name.equals(other.name)
                && (instance != null || owner.equals(other.owner));
    }

    @Override
    public int hashCode() {
        return 31 * System.identityHashCode(instance)
                + name.hashCode()
                + (instance == null ? owner.hashCode() : 0);
    }

    @Override
    public String toString() {
        return owner.replace('/', '.') + "." + name + (instance == null ? " (static)" : "");
    }
}
