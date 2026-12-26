package org.mpi_sws.jmc.strategies;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Names a static field by the class that declares it. The class an access names can be a subclass or an
 * implementing class: {@code Derived.x} is {@code Base.x} if {@code Derived} inherits it.
 *
 * <p>The first result for a class, field name and type that an access gives is kept in this JVM, so the name of a field
 * does not change, whatever the class loader of a later accessing thread is. Limits: a class is named by its name alone,
 * so two classes of one name from different class loaders are not told apart; if the class cannot be loaded or
 * inspected at the first access, the field keeps the name that the access gives it; a class loader of the program can
 * run code of its own in the search.
 */
public final class StaticFields {

    /** By the class an access names, the name of the field and its descriptor: the name of the declaring class. */
    private static final Map<String, String> DECLARING = new ConcurrentHashMap<>();

    private StaticFields() {}

    /**
     * The class that declares the static field an access names. The search does not ask for the class to be initialised.
     *
     * @param owner the internal name of the class the access names, for example {@code a/b/C}
     * @param name the name of the field
     * @param descriptor the type descriptor of the field, for example {@code I}
     * @return the internal name of the declaring class; {@code owner} if the class or the field is not found
     */
    public static String declaringClass(String owner, String name, String descriptor) {
        String key = owner + " " + name + " " + descriptor;
        String known = DECLARING.get(key);
        if (known != null) {
            return known;
        }
        String found = resolve(owner, name, descriptor);
        String first = DECLARING.putIfAbsent(key, found);
        return first == null ? found : first;
    }

    /** Asks the context class loader of the calling thread, then the loader of JMC. */
    private static String resolve(String owner, String name, String descriptor) {
        for (ClassLoader loader :
                new ClassLoader[] {
                    Thread.currentThread().getContextClassLoader(), StaticFields.class.getClassLoader()
                }) {
            try {
                Class<?> declaring =
                        find(Class.forName(owner.replace('/', '.'), false, loader), name, descriptor);
                if (declaring != null) {
                    return declaring.getName().replace('.', '/');
                }
            } catch (ClassNotFoundException | LinkageError | TypeNotPresentException e) {
                // the next loader
            }
        }
        return owner;
    }

    /** The order of the JVM's field resolution: the class, its interfaces, its superclass. */
    private static Class<?> find(Class<?> c, String name, String descriptor) {
        if (c == null) {
            return null;
        }
        for (Field f : c.getDeclaredFields()) {
            if (f.getName().equals(name) && f.getType().descriptorString().equals(descriptor)) {
                return c;
            }
        }
        for (Class<?> i : c.getInterfaces()) {
            Class<?> d = find(i, name, descriptor);
            if (d != null) {
                return d;
            }
        }
        return find(c.getSuperclass(), name, descriptor);
    }
}
