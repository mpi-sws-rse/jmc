package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The ownership check of {@code must} takes a static field as one field, whichever class an access names: {@code
 * Derived.x} is {@code Base.x} if {@code Derived} inherits it, and another field if {@code Derived} declares its own.
 */
public class MpInheritedStaticFieldTest {

    static class Base {
        static int x;
        static int hidden;
    }

    interface Tokens {
        Object TOKEN = new Object();
    }

    static class Holder implements Tokens {}

    static class Derived extends Base {
        static int hidden;
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(100)
                .reportPath("build/test-results/jmc-report").build())
                .check(new JmcFunctionalTestTarget("inherited-static", program::run));
    }

    /** Main reads after a process has written, with the ownership check. */
    private static void must(Runnable write, Runnable read) throws JmcCheckerException {
        String before = System.setProperty("jmc.must.ownership", "true");
        try {
            check("must", () -> {
                MpProcess.spawn("writer", write).await();
                read.run();
            });
        } finally {
            if (before == null) {
                System.clearProperty("jmc.must.ownership");
            } else {
                System.setProperty("jmc.must.ownership", before);
            }
        }
    }

    private static void mustRefuses(Runnable write, Runnable read) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> must(write, read));
        assertTrue(String.valueOf(e.getMessage()).contains("ownership:"), e.getMessage());
    }

    @RefusedAtFirstUse("Base")
    @Test
    void sameClass() {
        mustRefuses(() -> Base.x = 1, () -> Base.x++);
    }

    @RefusedAtFirstUse("Base")
    @Test
    void writeThroughTheSubclass() {
        mustRefuses(() -> Derived.x = 1, () -> Base.x++);
    }

    @RefusedAtFirstUse("Base")
    @Test
    void readThroughTheSubclass() {
        mustRefuses(() -> Base.x = 1, () -> Derived.x++);
    }

    /** The first use of the field is refused, before the ownership of it is looked at. */
    @Test
    void fieldOfAnInterface() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> must(() -> Tokens.TOKEN.hashCode(), () -> Holder.TOKEN.hashCode()));
        assertEquals("not supported: class "
                + "org.mpi_sws.jmc.test.mp.MpInheritedStaticFieldTest$Tokens"
                + " is an interface with a field that is not a constant", e.getMessage());
    }

    @RefusedAtFirstUse("Derived")
    @Test
    void hiddenFieldIsAnotherField() {
        assertDoesNotThrow(() -> must(() -> Derived.hidden = 1, () -> Base.hidden++));
    }
}
