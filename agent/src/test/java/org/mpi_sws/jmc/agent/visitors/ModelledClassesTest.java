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
        assertFalse(modelled(C + "ConcurrentHashMap", "size", "()I"));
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
}
