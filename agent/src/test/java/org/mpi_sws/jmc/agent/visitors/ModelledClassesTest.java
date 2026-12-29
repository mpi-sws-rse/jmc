package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ModelledClassesTest {

    private static final String C = "java/util/concurrent/";
    private static final String R = "org/mpi_sws/jmc/api/util/concurrent/";

    private static boolean modelled(String owner, String name, String descriptor) {
        return ModelledClasses.isModelled(owner, name, descriptor, false);
    }

    @Test
    void whatIsNotListedIsRefused() {
        assertFalse(modelled(C + "Semaphore", "acquire", "()V"));
        assertFalse(modelled(C + "locks/Lock", "lock", "()V"));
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
