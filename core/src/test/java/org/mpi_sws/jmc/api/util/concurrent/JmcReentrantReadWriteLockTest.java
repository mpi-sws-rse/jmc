package org.mpi_sws.jmc.api.util.concurrent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The replacement must not inherit a method that would work on the superclass's own lock. */
public class JmcReentrantReadWriteLockTest {

    private static Set<String> inherited(Class<?> type) {
        Set<String> names = new TreeSet<>();
        for (Class<?> c = type.getSuperclass(); c != Object.class; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                int modifiers = method.getModifiers();
                if (Modifier.isStatic(modifiers)
                        || !(Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers))) {
                    continue;
                }
                try {
                    type.getDeclaredMethod(method.getName(), method.getParameterTypes());
                } catch (NoSuchMethodException e) {
                    names.add(method.getName());
                }
            }
        }
        return names;
    }

    /** The methods that remain are final in the JDK. */
    @Test
    public void everyMethodThatCanBeOverriddenIs() {
        assertEquals(
                Set.of("isFair", "hasQueuedThread", "hasQueuedThreads", "getQueueLength"),
                inherited(JmcReentrantReadWriteLock.class));
        for (Class<?> part :
                List.of(
                        JmcReentrantReadWriteLock.ReadLock.class,
                        JmcReentrantReadWriteLock.WriteLock.class)) {
            assertEquals(Set.of(), inherited(part));
        }
        assertEquals(ReentrantReadWriteLock.class, JmcReentrantReadWriteLock.class.getSuperclass());
    }
}
