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
 * <p>A fourth kind is the value a map holds for a key, as a model of a concurrent map reports
 * it: the object is the map, the owner is {@link #KEY_OWNER} and the name is a text that the
 * model gives the key, the same for equal keys in every run and different for keys that are
 * not equal. Such a location is no field: it is treated as volatile, and its initial value
 * is {@code null}, the key being absent from a map that is new. A map that has entries
 * which no event of the run has put there must not be reported in this way.
 *
 * <p>What treating a key as volatile means: a call that gets the value another thread has
 * put happens after that put, which is what Java promises for a concurrent collection, and
 * calls on different keys, or on two maps, are not ordered by happens-before. But all these
 * accesses are in the one order of the synchronisation actions of an execution. So the
 * calls of the maps of a program are explored as if each took effect at one instant, also
 * across keys: the execution in which one thread puts {@code a} and then finds {@code b}
 * absent while another puts {@code b} and then finds {@code a} absent is not explored.
 * The documentation of {@code ConcurrentHashMap} says that a retrieval reflects the updates
 * completed at its onset, which excludes that execution if it is read as a statement about
 * one time for all threads. Its formal version, that an update happens before a retrieval
 * that reports its value, does not exclude it, and neither does the rule of the memory
 * model for collections. So this is a limit: for a program whose result depends on such an
 * execution the strategy can miss a failure.
 *
 * <p>Two locations are equal if they name the same field of the same object (compared by
 * identity), the same static field, the same element of the same array or the same key text
 * of the same map. A field is identified by the class that declares it, whichever class
 * the access names, so a field that hides a field of the same name in a superclass is
 * another location than the hidden one. Classes and
 * fields are told apart by their names only: two classes of one name from two class loaders
 * are one class here, and a field is looked up without its type. The location also knows
 * whether the field is declared {@code volatile}.
 */
final class FieldLocation {

    /** The object, or {@code null} for a static field. */
    private final Object instance;

    /**
     * The internal name of the class that declares the field (of the class the access names,
     * if the field was not found), {@link JmcArrays#OWNER} for an element of an array, or
     * {@link #KEY_OWNER} for the value a map holds for a key.
     */
    private final String owner;

    /** The field name; the index of an element; the text of a key. */
    private final String name;

    /**
     * The owner name in the events of the value a map holds for a key. No class has this
     * internal name.
     */
    static final String KEY_OWNER = "[key]";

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
     * @param instance the object, or {@code null} for a static field; the array; the map
     * @param owner the internal name of the class the access names; this can be a subclass
     *     of the class that declares the field, or a class that implements the interface that
     *     declares it; for an element and for a key the owner name of its kind
     * @param name the field name; the index of an element; the text of a key
     */
    FieldLocation(Object instance, String owner, String name) {
        this.instance = instance;
        this.owner =
                owner.equals(JmcArrays.OWNER) || owner.equals(KEY_OWNER)
                        ? owner
                        : declaring(instance, owner, name);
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

    /**
     * The name of the field, qualified by {@link #owner}; the index of an element; the text
     * of a key.
     */
    String fieldName() {
        if (isElement()) {
            return "[" + name + "]";
        }
        if (isKey()) {
            return "{" + name + "}";
        }
        return owner.replace('/', '.') + "." + name;
    }

    /** Whether the location is an element of an array. */
    private boolean isElement() {
        return owner.equals(JmcArrays.OWNER);
    }

    /** Whether the location is the value a map holds for a key. */
    private boolean isKey() {
        return owner.equals(KEY_OWNER);
    }

    /** Whether the field is static. */
    boolean isStatic() {
        return instance == null;
    }

    /** The prefix of the internal names of the classes that stand for the atomic classes. */
    private static final String ATOMIC = "org/mpi_sws/jmc/api/util/concurrent/JmcAtomic";

    /**
     * Whether the field is declared {@code volatile}, or holds the value of an object that
     * stands for an atomic object (the value of an atomic object is a volatile field), or
     * the location is the value a map holds for a key.
     */
    boolean isVolatile() {
        if (isElement()) {
            return false;
        }
        if (isKey()) {
            return true;
        }
        return owner.startsWith(ATOMIC) && name.equals("value")
                || Modifier.isVolatile(field().getModifiers());
    }

    /**
     * Reads the current value of the field from memory.
     *
     * @return the value, boxed if the field has a primitive type; for the value a map holds
     *     for a key {@code null}, whatever the map holds: the strategy asks for the value
     *     only before the first access of a run, when the key is absent
     */
    Object load() {
        if (isElement()) {
            return Array.get(instance, Integer.parseInt(name));
        }
        if (isKey()) {
            return null;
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
        if (isKey()) {
            return "map key " + name;
        }
        return owner.replace('/', '.') + "." + name + (instance == null ? " (static)" : "");
    }
}
