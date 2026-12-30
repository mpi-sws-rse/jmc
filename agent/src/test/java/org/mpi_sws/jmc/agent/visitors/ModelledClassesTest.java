package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Type;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

class ModelledClassesTest {

    private static final String C = "java/util/concurrent/";
    private static final String R = "org/mpi_sws/jmc/api/util/concurrent/";

    /** The locks and maps that the program can hold through an interface. */
    private static final List<String> REPLACEMENTS =
            List.of(
                    "JmcReentrantLock",
                    "JmcCondition",
                    "JmcReentrantReadWriteLock",
                    "JmcReentrantReadWriteLock$ReadLock",
                    "JmcReentrantReadWriteLock$WriteLock",
                    "JmcConcurrentSkipListMap");

    private static boolean modelled(String owner, String name, String descriptor) {
        return ModelledClasses.isModelled(owner, name, descriptor, false);
    }

    @Test
    void whatIsNotListedIsRefused() {
        assertFalse(modelled(C + "Semaphore", "acquire", "()V"));
        assertFalse(modelled(C + "locks/StampedLock", "writeLock", "()J"));
        assertFalse(modelled(C + "ClassOfALaterJdk", "run", "()V"));
        assertTrue(modelled(C + "ExecutorService", "shutdown", "()V"));
        assertTrue(modelled("java/util/ArrayList", "size", "()I"));
    }

    /** Declared by the replacement, inherited from the program's view of the JDK, or neither. */
    @Test
    void methodsOfAReplacement() {
        assertTrue(modelled(R + "JmcAtomicInteger", "getAndIncrement", "()I"));
        assertFalse(modelled(R + "JmcAtomicInteger", "lazySet", "(I)V"));
        assertTrue(modelled(R + "JmcAtomicInteger", "hashCode", "()I"));
        assertTrue(modelled(R + "JmcThread", "setDaemon", "(Z)V"));
        assertFalse(modelled(R + "JmcAtomicDouble", "get", "()D"));
    }

    /** An inherited method of the JDK's pool would work on the pool that JMC does not use. */
    @Test
    void methodsThatRunTheCodeOfThePoolOfTheJdk() {
        for (String pool : new String[] {R + "JmcExecutorService", C + "ThreadPoolExecutor"}) {
            assertTrue(modelled(pool, "shutdown", "()V"), pool);
            assertFalse(modelled(pool, "getActiveCount", "()I"), pool);
        }
        assertFalse(ModelledClasses.isModelled(C + "ThreadPoolExecutor", "shutdown", "()V", true));
    }

    /** The JDK's names stay in the program; what the replacement does not override is refused. */
    @Test
    void collectionsAndTheReadWriteLock() {
        String lock = C + "locks/ReentrantReadWriteLock";
        assertTrue(modelled(lock, "readLock", "()L" + lock + "$ReadLock;"));
        assertFalse(modelled(lock, "hasQueuedThreads", "()Z"));
        assertTrue(modelled(lock + "$WriteLock", "lock", "()V"));
        assertTrue(modelled(C + "locks/Lock", "unlock", "()V"));
        assertTrue(modelled(C + "ConcurrentSkipListMap", "size", "()I"));
        assertTrue(modelled(C + "ConcurrentMap", "size", "()I"));
        assertTrue(modelled(C + "CopyOnWriteArrayList", "size", "()I"));
        assertFalse(modelled(C + "ConcurrentHashMap", "size", "()I"));
        assertTrue(modelled(R + "JmcConcurrentHashMap", "size", "()I"));
        assertTrue(modelled(R + "JmcConcurrentHashMap$KeySetView", "retainAll", "(Ljava/util/Collection;)Z"));
        assertFalse(modelled(R + "JmcConcurrentHashMap", "forEachKey", "(JLjava/util/function/Consumer;)V"));
        assertEquals(
                "java.util.concurrent.ConcurrentHashMap",
                ModelledClasses.jdkName(R + "JmcConcurrentHashMap"));
    }

    /** What a replacement does not declare would work on the empty vector of its superclass. */
    @Test
    void vectorAndStack() {
        assertTrue(modelled("java/util/Vector", "elementAt", "(I)Ljava/lang/Object;"));
        assertTrue(modelled("java/util/Stack", "pop", "()Ljava/lang/Object;"));
        assertTrue(modelled("java/util/Stack", "elementAt", "(I)Ljava/lang/Object;"));
        assertFalse(modelled("java/util/Vector", "parallelStream", "()Ljava/util/stream/Stream;"));
        assertFalse(modelled("java/util/Vector", "methodOfALaterJdk", "()V"));
        assertFalse(ModelledClasses.isModelled("java/util/Vector", "<init>", "()V", true));
        assertTrue(ModelledClasses.isModelled(R + "JmcVector", "<init>", "(II)V", true));
        assertTrue(ModelledClasses.canBeOfTheJdk("java/util/Vector"));
        assertTrue(ModelledClasses.isUncontrolled("java/util/Stack"));
        assertEquals("java.util.Vector", ModelledClasses.jdkName(R + "JmcVector"));
        assertEquals("java.util.Stack", ModelledClasses.jdkName(R + "JmcStack"));
        assertEquals(List.of(), ModelledClasses.unmodelledMethods(R + "JmcStack"));
    }

    private static boolean declares(Class<?> replacement, Method method) {
        try {
            replacement.getDeclaredMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * The answer for an interface is that of one replacement. Every other replacement which the
     * program can hold through the interface has to declare the method too, or it runs unmodelled.
     * A replacement refuses tryLock with a time limit by itself.
     */
    @Test
    void replacementsOfOneInterfaceAgree() throws Exception {
        List<String> missing = new ArrayList<>();
        for (String type :
                List.of(
                        C + "locks/Lock",
                        C + "locks/Condition",
                        C + "locks/ReadWriteLock",
                        C + "ConcurrentMap",
                        C + "ConcurrentNavigableMap")) {
            Class<?> face = Class.forName(type.replace('/', '.'));
            for (String name : REPLACEMENTS) {
                Class<?> replacement =
                        Class.forName(
                                (R + name).replace('/', '.'), false, getClass().getClassLoader());
                if (!face.isAssignableFrom(replacement)) {
                    continue;
                }
                for (Method m : face.getMethods()) {
                    String descriptor = Type.getMethodDescriptor(m);
                    if (!Modifier.isStatic(m.getModifiers())
                            && modelled(type, m.getName(), descriptor)
                            && !declares(replacement, m)) {
                        missing.add(name + "." + m.getName() + descriptor);
                    }
                }
            }
        }
        assertEquals(List.of(), missing);
    }

    @Test
    void namesAreThoseOfTheJdk() {
        assertEquals(
                "java.util.concurrent.atomic.AtomicLong",
                ModelledClasses.jdkName(R + "JmcAtomicLong"));
        assertEquals("java.lang.Thread", ModelledClasses.jdkName(R + "JmcThread"));
        assertEquals("java.util.concurrent.Executors", ModelledClasses.jdkName(R + "JmcExecutors"));
        assertEquals("java.util.concurrent.Semaphore", ModelledClasses.jdkName(C + "Semaphore"));
    }

    /** Scala's references are not subclasses of those of the JDK. */
    @Test
    void referencesOfScala() {
        assertFalse(modelled("scala/ref/WeakReference", "clear", "()V"));
        assertFalse(modelled("scala/ref/Reference", "enqueue", "()Z"));
        assertFalse(modelled("scala/ref/ReferenceQueue", "poll", "()Lscala/Option;"));
        assertFalse(modelled("scala/ref/ReferenceQueue", "remove", "()Lscala/Option;"));
        assertTrue(modelled("scala/ref/WeakReference", "get", "()Lscala/Option;"));
        // what a class that mixes in the trait calls, with Scala 2.13 and 2.11
        String wrapper = "(Lscala/ref/ReferenceWrapper;)";
        assertFalse(modelled("scala/ref/ReferenceWrapper", "clear$", wrapper + "V"));
        assertFalse(modelled("scala/ref/ReferenceWrapper$class", "enqueue", wrapper + "Z"));
        assertFalse(modelled("scala/ref/ReferenceWrapper", "clear", "()V"));
        assertTrue(modelled("scala/ref/ReferenceWrapper", "get$", wrapper + "Lscala/Option;"));
        assertEquals(3, ModelledClasses.unmodelledMethods("scala/ref/ReferenceQueue").size());
    }
}
