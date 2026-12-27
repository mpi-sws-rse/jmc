package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link JmcRuntimeUtils#isRegisteredWithStaticInitializer} says whether a class is registered as
 * one with a static initializer. The classes of these tests are not instrumented, so the test
 * registers a class itself, as the initializer of an instrumented class does.
 */
class StaticFieldsAreSetAgainTest {

    /** The class that is registered. */
    static final class Registered {

        /** What the agent adds: the runtime calls it when an iteration after the first starts. */
        static void $staticInitExplicit() {}
    }

    /** A class that nothing registers. */
    static final class NotRegistered {}

    /** The name of a class as a field event carries it, with slashes. */
    private static String withSlashes(Class<?> clazz) {
        return clazz.getName().replace('.', '/');
    }

    /** The answer is true from the registration on, for both forms of the name. */
    @Test
    void registeredClass() {
        assertFalse(JmcRuntimeUtils.isRegisteredWithStaticInitializer(Registered.class.getName()));
        JmcRuntimeUtils.registerStaticInitializedClass(Registered.class);
        assertTrue(JmcRuntimeUtils.isRegisteredWithStaticInitializer(Registered.class.getName()));
        assertTrue(
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(withSlashes(Registered.class)));
    }

    /** The answer is false for a class that is not registered, for both forms of the name. */
    @Test
    void classThatIsNotRegistered() {
        assertFalse(
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(NotRegistered.class.getName()));
        assertFalse(
                JmcRuntimeUtils.isRegisteredWithStaticInitializer(
                        withSlashes(NotRegistered.class)));
    }
}
