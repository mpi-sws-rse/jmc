package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The {@code mp-state} strategy, selected by its name, on programs that the agent instruments: a daemon waits for
 * ever, main's final request ends it, and the {@code finally} block that runs then writes memory. Main reads that
 * memory after {@code MpProcess.runMain}. The value is one that no execution of the program produces, so the check
 * must fail; if it passed, main's assertion, which fails in the program, would go unseen. A class that only the {@code
 * finally} block has used is initialised again when main first uses it, so main reads there what the program reads.
 *
 * <p>The accesses are those the agent reports: a field of an object that both tasks have captured, an inherited field,
 * and a static field. Accesses to array elements are reported only with the agent's option {@code readValues}, which
 * these tests run without.
 */
public class MpCleanupMemoryCheckTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report-cleanup-memory";

    /** A flag in an object. */
    private static class Flag {
        boolean done;
    }

    /** The same flag, inherited. */
    private static final class SubFlag extends Flag {}

    /** A static flag. It has an initial value, so the runtime sets it again before each execution. */
    private static final class Shared {
        static boolean done = Boolean.parseBoolean("false");
    }

    private static JmcModelCheckerReport check(String name, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-state").numIterations(100)
                .seed(1L).reportPath(REPORT_PATH).build()).check(new JmcFunctionalTestTarget(name, program::run));
    }

    /** A daemon that waits for ever and then runs {@code cleanup}; after {@code runMain} main does {@code after}. */
    private static void program(Runnable cleanup, Runnable after) {
        MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
            try {
                Channel.recv(CommunicationModel.P2P);
            } finally {
                cleanup.run();
            }
        }));
        after.run();
    }

    private static void refused(String name, String place, Runnable program) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(name, program));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("task 1 read ") && why.contains(place + ", which process 2 wrote after the check had"
                + " ended it"), why);
    }

    /** The check fails with this text: that of main's own assertion, where the program fails too, or of a refusal. */
    private static void failsWith(String name, String message, Runnable program) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(name, program));
        assertTrue(String.valueOf(e.getMessage()).contains(message), e.getMessage());
    }

    /** A field of an object that the daemon and main have captured. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void field_writtenByCleanup_isRefused() {
        refused("cleanup-field", "MpCleanupMemoryCheckTest$Flag.done", () -> {
            Flag flag = new Flag();
            program(() -> flag.done = true, () -> assertTrue(flag.done, "daemon not done"));
        });
    }

    /** The daemon writes the field through the subclass, main reads it through the superclass that declares it. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void inheritedField_writtenByCleanup_isRefused() {
        refused("cleanup-inherited-field", ".done", () -> {
            SubFlag sub = new SubFlag();
            Flag base = sub;
            program(() -> sub.done = true, () -> assertTrue(base.done, "daemon not done"));
        });
    }

    /** A static field of a class that main uses only after the {@code finally} block: main's assertion fails. */
    @RefusedAtFirstUse("Shared")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void staticField_writtenByCleanup_mainFails() {
        failsWith("cleanup-static-field", "daemon not done",
                () -> program(() -> Shared.done = true, () -> assertTrue(Shared.done, "daemon not done")));
    }

    /** A static flag that main reads before the daemon's {@code finally} block writes it. */
    private static final class UsedFirst {
        static boolean done = Boolean.parseBoolean("false");
    }

    /**
     * A static field of a class that main has used before: main reads it inside {@code runMain}, the {@code finally}
     * block of the daemon sets it, and main reads it again afterwards. The class was initialised by main, in the
     * execution, so the value that the {@code finally} block wrote is what main would read: refused.
     */
    @RefusedAtFirstUse("UsedFirst")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void staticFieldUsedByMainFirst_writtenByCleanup_isRefused() {
        refused("cleanup-static-used-first", "MpCleanupMemoryCheckTest$UsedFirst.done", () -> {
            MpProcess.runMain(() -> {
                assertTrue(!UsedFirst.done, "not set at the start");
                MpProcess.spawnDaemon(() -> {
                    try {
                        Channel.recv(CommunicationModel.P2P);
                    } finally {
                        UsedFirst.done = true;
                    }
                });
            });
            assertTrue(UsedFirst.done, "daemon not done");
        });
    }

    /** The daemon sets the flag after its receive, not in a {@code finally} block: main's assertion fails. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void field_writtenAfterTheReceive_mainFails() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("no-cleanup", () -> {
            Flag flag = new Flag();
            MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                Channel.recv(CommunicationModel.P2P);
                flag.done = true;
            }));
            assertTrue(flag.done, "daemon not done");
        }));
        assertTrue(String.valueOf(e.getMessage()).contains("daemon not done"), e.getMessage());
    }

    /**
     * The {@code finally} block writes an object of the daemon only, and main reads and writes one of its own, of the
     * same class: the check passes. Big steps: one execution.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void separateObjects_pass() throws Exception {
        JmcModelCheckerReport r = check("cleanup-separate-objects", () -> {
            Flag daemons = new Flag();
            Flag mains = new Flag();
            program(() -> daemons.done = true, () -> {
                assertTrue(!mains.done, "nobody has set main's flag");
                mains.done = true;
                assertTrue(mains.done, "main has set its flag");
            });
        });
        assertEquals(1, r.getTotalIterations());
    }

    /** A class that no code uses before the {@code finally} block does. */
    private static final class Limits {
        static int limit = Integer.parseInt("5");
    }

    /**
     * The {@code finally} block is the first code to use a class, so the class is initialised there. Main then reads
     * its static field. The value is the one main would get by initialising the class itself: the check passes.
     */
    @RefusedAtFirstUse("Limits")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void classFirstUsedByCleanup_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-initialises-class", () -> program(
                () -> assertEquals(5, Limits.limit), () -> assertEquals(5, Limits.limit)));
        assertEquals(1, r.getTotalIterations());
    }

    /** Declares a field of the same name as its superclass, which hides the inherited one. */
    private static final class HidingFlag extends Flag {
        boolean done;
    }

    /** The {@code finally} block sets the field of the subclass, and main reads the hidden one: the check passes. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void hiddenField_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-hidden-field", () -> {
            HidingFlag flag = new HidingFlag();
            program(() -> flag.done = true, () -> assertTrue(!((Flag) flag).done, "nobody has set the hidden field"));
        });
        assertEquals(1, r.getTotalIterations());
    }

    /** Main writes the hidden field and then reads the one that the {@code finally} block has set: refused. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void hidingField_writtenByCleanup_isRefused() {
        refused("cleanup-hiding-field", "MpCleanupMemoryCheckTest$HidingFlag.done", () -> {
            HidingFlag flag = new HidingFlag();
            program(() -> flag.done = true, () -> {
                ((Flag) flag).done = false;
                assertTrue(flag.done, "daemon not done");
            });
        });
    }

    /** Inherits the static flag. */
    private static final class SubShared extends SharedBase {}

    /** A static flag. */
    private static class SharedBase {
        static boolean done = Boolean.parseBoolean("false");
    }

    /** The {@code finally} block sets a static field through a subclass: main's assertion fails. */
    @RefusedAtFirstUse("SharedBase")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void inheritedStaticField_writtenByCleanup_mainFails() {
        failsWith("cleanup-inherited-static", "daemon not done",
                () -> program(() -> SubShared.done = true, () -> assertTrue(SharedBase.done, "daemon not done")));
    }

    /** A constant of an interface, which is computed when the interface is initialised. */
    private interface Defaults {
        int SIZE = Integer.parseInt("7");
    }

    /** Inherits the constant. */
    private static final class WithDefaults implements Defaults {}

    /**
     * The {@code finally} block is the first code to use a constant of an interface; main uses it
     * through a class. Either use is refused, and the message names the interface.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void interfaceConstantFirstUsedByCleanup_isRefused() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check("cleanup-interface-constant", () -> program(
                        () -> assertEquals(7, Defaults.SIZE),
                        () -> assertEquals(7, WithDefaults.SIZE))));
        assertEquals("not supported: class "
                + "org.mpi_sws.jmc.test.mp.MpCleanupMemoryCheckTest$Defaults"
                + " is an interface with a field that is not a constant", e.getMessage());
    }

    /** Settings with a value that the constructor sets. */
    private static final class Settings {
        int limit = 5;
    }

    /** A class that makes an object when it is initialised. */
    private static final class SettingsHolder {
        static Settings settings = new Settings();
    }

    /** The object that a static initialiser makes in the {@code finally} block is the one main would get. */
    @RefusedAtFirstUse("SettingsHolder")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void objectOfInitialiserFirstUsedByCleanup_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-initialises-object", () -> program(
                () -> assertEquals(5, SettingsHolder.settings.limit),
                () -> assertEquals(5, SettingsHolder.settings.limit)));
        assertEquals(1, r.getTotalIterations());
    }

    /** A class that makes an atomic counter when it is initialised. */
    private static final class CounterHolder {
        static AtomicInteger counter = new AtomicInteger(5);
    }

    /** The same for an atomic counter. */
    @RefusedAtFirstUse("CounterHolder")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void atomicOfInitialiserFirstUsedByCleanup_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-initialises-atomic", () -> program(
                () -> assertEquals(5, CounterHolder.counter.get()),
                () -> assertEquals(5, CounterHolder.counter.get())));
        assertEquals(1, r.getTotalIterations());
    }

    /** A static flag that the initialiser of another class sets. */
    private static final class Marks {
        static boolean done = Boolean.parseBoolean("false");
    }

    /** A class whose initialiser sets the flag of {@link Marks}. */
    private static final class Marker {
        static int marked = Integer.parseInt("1");

        static {
            Marks.done = true;
        }
    }

    /** The {@code finally} block uses a class whose initialiser sets a static field of another class: refused. */
    @RefusedAtFirstUse("Marks")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void otherClassSetByInitialiser_isRefused() {
        String nested = MpCleanupMemoryCheckTest.class.getName() + "$";
        failsWith("cleanup-initialiser-sets-other", "not supported: the static initializer of class " + nested
                + "Marker, which only clean-up code of a stopped thread has used, has written a static field of class "
                + nested + "Marks", () -> program(
                () -> assertEquals(1, Marker.marked), () -> assertTrue(Marks.done, "daemon not done")));
    }

    /** A class whose initialiser throws. */
    private static final class Broken {
        static int number = Integer.parseInt("none");
    }

    /**
     * The {@code finally} block catches the error of an initialiser and then sets the flag: refused.
     *
     * <p>Where the agent initializes classes at their first use in every execution, the first use of the class is
     * refused under {@code mp-state} before its initialiser runs. That refusal is raised in the {@code finally}
     * block of a process that is being stopped, where it is only logged; the flag is never set, and the check ends
     * with main's own failed assertion.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void writeAfterFailedInitialiser_isRefused() {
        Runnable program = () -> {
            Flag flag = new Flag();
            program(() -> {
                try {
                    assertEquals(0, Broken.number);
                } catch (ExceptionInInitializerError e) {
                    flag.done = true;
                }
            }, () -> assertTrue(flag.done, "daemon not done"));
        };
        if (RefusedAtFirstUse.Interceptor.optionIsOn()) {
            JmcCheckerException e =
                    assertThrows(JmcCheckerException.class, () -> check("cleanup-initialiser-throws", program));
            assertTrue(String.valueOf(e.getMessage()).contains("daemon not done"), e.getMessage());
        } else {
            refused("cleanup-initialiser-throws", "MpCleanupMemoryCheckTest$Flag.done", program);
        }
    }

    /** A static flag. */
    private static final class Source {
        static boolean done = Boolean.parseBoolean("false");
    }

    /** A class whose initialiser copies the flag. */
    private static final class Copy {
        static boolean seen = Source.done;
    }

    /**
     * The {@code finally} block sets a flag and then uses a class whose initialiser copies it. In the program main runs
     * the initialiser, which copies false, and main's assertion fails; so it does in the check.
     */
    @RefusedAtFirstUse("Copy")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void initialValueCopiedFromCleanupWrite_mainFails() {
        failsWith("cleanup-initialiser-copies", "daemon not done", () -> program(() -> {
            Source.done = true;
            assertTrue(Copy.seen, "copied");
        }, () -> assertTrue(Copy.seen, "daemon not done")));
    }

    /** A class with an ordinary initial value. */
    private static final class Plain {
        static int limit = Integer.parseInt("5");
    }

    /**
     * The {@code finally} block reads back what it wrote to an object of its own, and is then the first to use a class.
     * Main reads the ordinary initial value, and the check passes.
     */
    @RefusedAtFirstUse("Plain")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void initialValueAfterReadBack_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-read-back", () -> program(() -> {
            Flag own = new Flag();
            own.done = true;
            assertTrue(own.done, "read back");
            assertEquals(5, Plain.limit);
        }, () -> assertEquals(5, Plain.limit)));
        assertEquals(1, r.getTotalIterations());
    }

    /** A class whose initialiser records its thread. */
    private static final class Created {
        static Object creator = Thread.currentThread();
    }

    /**
     * In the program main runs the initialiser, and its assertion that another thread did fails; so it does in the
     * check, although the {@code finally} block has run the initialiser before.
     */
    @RefusedAtFirstUse("Created")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void initialiserRecordingItsThread_mainFails() {
        failsWith("cleanup-initialiser-thread", "initialised by main", () -> program(
                () -> assertTrue(Created.creator == Thread.currentThread(), "initialised here"),
                () -> assertTrue(Created.creator != Thread.currentThread(), "initialised by main")));
    }

    /** An enum whose initialiser records the thread that runs it. */
    private enum CreatedOnce {
        ONLY;

        static final Object CREATOR = Thread.currentThread();
    }

    /**
     * JMC does not initialise an enum again, so an enum would keep the thread that the {@code finally} block's first
     * use recorded. It cannot: a static field of an enum that holds an object which can change is refused, as one
     * that is not final is. The same refusal comes where classes are initialised at their first use.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void enumInitialiserRecordingItsThread_isRefused() {
        failsWith("cleanup-enum-initialiser-thread", "not supported: enum " + CreatedOnce.class.getName()
                + " has the static field CREATOR that can change", () -> program(
                () -> assertTrue(CreatedOnce.CREATOR == Thread.currentThread(), "initialised here"),
                () -> assertTrue(CreatedOnce.CREATOR != Thread.currentThread(), "initialised by main")));
    }

    /** A static flag for {@link CopiedOnce}. */
    private static final class LaterForTheEnum {
        static boolean done = Boolean.parseBoolean("false");
    }

    /** An enum whose initialiser copies the flag into a field that cannot change. */
    private enum CopiedOnce {
        ONLY;

        static final boolean SEEN = LaterForTheEnum.done;
    }

    /**
     * Pins a documented limit, a pass that should fail: JMC does not initialise an enum again, so it keeps what the
     * {@code finally} block's first use copied. In the program main sets the flag and then runs the initialiser, which
     * copies true, and main's assertion fails; in the check the old value stays copied, and the check passes.
     */
    @RefusedAtFirstUse("LaterForTheEnum")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void enumInitialiserCopyingTooEarly_isNotNoticed() throws Exception {
        JmcModelCheckerReport r = check("cleanup-enum-initialiser-copies-early", () -> program(
                () -> assertTrue(!CopiedOnce.SEEN, "not set yet"), () -> {
                    LaterForTheEnum.done = true;
                    assertTrue(!CopiedOnce.SEEN, "copied after main has set the flag");
                }));
        assertEquals(1, r.getTotalIterations());
    }

    /** A static flag. */
    private static final class Later {
        static boolean done = Boolean.parseBoolean("false");
    }

    /** A class whose initialiser copies the flag. */
    private static final class EarlyCopy {
        static boolean seen = Later.done;
    }

    /**
     * In the program main sets the flag and then runs the initialiser, which copies true, and main's assertion fails;
     * so it does in the check, although the {@code finally} block has run the initialiser before main set the flag.
     */
    @RefusedAtFirstUse("Later")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void initialiserCopyingTooEarly_mainFails() {
        failsWith("cleanup-initialiser-copies-early", "copied after main has set the flag", () -> program(
                () -> assertTrue(!EarlyCopy.seen, "not set yet"), () -> {
                    Later.done = true;
                    assertTrue(!EarlyCopy.seen, "copied after main has set the flag");
                }));
    }
}
