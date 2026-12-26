package org.mpi_sws.jmc.strategies.jmt;

import org.mpi_sws.jmc.runtime.JmcArrays;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A shared memory location: an instance field of an object, a static field of a class, or an
 * element of an array. For an element the object is the array, the owner is {@link
 * JmcArrays#OWNER} and the name is the index; an element is never volatile.
 *
 * <p>Two locations are equal if they name the same field of the same object (compared by
 * identity) or the same static field, whichever class the access names it by: a field is
 * identified by the class that declares it, so a field that hides a field of the same name
 * in a superclass is another location than the hidden one. Classes and
 * fields are told apart by their names only: two classes of one name from two class loaders
 * are one class here, and a field is looked up without its type. The location also knows
 * whether the field is declared {@code volatile}.
 */
final class FieldLocation {

    /** The object, or {@code null} for a static field. */
    private final Object instance;

    /**
     * The internal name of the class that declares the field (of the class the access names,
     * if the field was not found), or {@link JmcArrays#OWNER} for an element of an array.
     */
    private final String owner;

    /** The field name. */
    private final String name;

    /** The field, resolved lazily; {@code null} until {@link #field()} is called. */
    private Field field;

    /**
     * For a class and the name of a field an access names by it: the internal name of the
     * class that declares the field.
     */
    private static final ClassValue<Map<String, String>> DECLARING =
            new ClassValue<>() {
                @Override
                protected Map<String, String> computeValue(Class<?> type) {
                    return new ConcurrentHashMap<>();
                }
            };

    /**
     * Creates the location an access names.
     *
     * @param instance the object, or {@code null} for a static field
     * @param owner the internal name of the class the access names; this can be a subclass
     *     of the class that declares the field, or a class that implements the interface that
     *     declares it
     * @param name the field name
     */
    FieldLocation(Object instance, String owner, String name) {
        this.instance = instance;
        this.owner = owner.equals(JmcArrays.OWNER) ? owner : declaring(instance, owner, name);
        this.name = name;
    }

    /**
     * The internal name of the class that declares a field, or the given class if the field
     * is not found. The class the access names is looked up as in {@link #field()}; a lookup
     * that fails is not remembered.
     */
    private static String declaring(Object instance, String owner, String name) {
        try {
            String className = owner.replace('/', '.');
            Class<?> named = null;
            if (instance != null) {
                for (Class<?> c = instance.getClass(); c != null; c = c.getSuperclass()) {
                    if (c.getName().equals(className)) {
                        named = c;
                        break;
                    }
                }
            }
            if (named == null) {
                named =
                        Class.forName(
                                className, false, Thread.currentThread().getContextClassLoader());
            }
            Map<String, String> ofClass = DECLARING.get(named);
            String known = ofClass.get(name);
            if (known != null) {
                return known;
            }
            Field declared = find(named, name);
            if (declared == null) {
                return owner;
            }
            String declaring = declared.getDeclaringClass().getName().replace('.', '/');
            ofClass.put(name, declaring);
            return declaring;
        } catch (ClassNotFoundException | LinkageError e) {
            return owner;
        }
    }

    /** The object, or {@code null} for a static field. */
    Object instance() {
        return instance;
    }

    /** The name of the field, qualified by {@link #owner}; the index of an element. */
    String fieldName() {
        if (isElement()) {
            return "[" + name + "]";
        }
        return owner.replace('/', '.') + "." + name;
    }

    /** Whether the location is an element of an array. */
    private boolean isElement() {
        return owner.equals(JmcArrays.OWNER);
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
        if (isElement()) {
            return false;
        }
        return owner.startsWith(ATOMIC) && name.equals("value")
                || Modifier.isVolatile(field().getModifiers());
    }

    /**
     * Reads the current value of the field from memory.
     *
     * @return the value, boxed if the field has a primitive type
     */
    Object load() {
        if (isElement()) {
            return Array.get(instance, Integer.parseInt(name));
        }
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
     * interfaces, in the order in which the Java virtual machine searches for a field (by the
     * name alone, without the type).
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
            field = find(start, name);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("cannot resolve " + this, e);
        }
        if (field == null) {
            throw new IllegalStateException("cannot resolve " + this);
        }
        field.setAccessible(true);
        return field;
    }

    private static Field find(Class<?> c, String name) {
        if (c == null) {
            return null;
        }
        try {
            return c.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            for (Class<?> i : c.getInterfaces()) {
                Field f = find(i, name);
                if (f != null) {
                    return f;
                }
            }
            return find(c.getSuperclass(), name);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof FieldLocation)) {
            return false;
        }
        FieldLocation other = (FieldLocation) o;
        return instance == other.instance && name.equals(other.name) && owner.equals(other.owner);
    }

    @Override
    public int hashCode() {
        return 31 * System.identityHashCode(instance) + name.hashCode() + owner.hashCode();
    }

    @Override
    public String toString() {
        if (isElement()) {
            return "array element " + name;
        }
        return owner.replace('/', '.') + "." + name + (instance == null ? " (static)" : "");
    }
}
