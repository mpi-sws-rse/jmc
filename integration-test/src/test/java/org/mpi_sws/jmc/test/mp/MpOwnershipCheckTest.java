package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
import org.mpi_sws.jmc.mp.events.MpMessage;

import java.util.concurrent.locks.ReentrantLock;

/**
 * The ownership check of {@code must} ({@code -Djmc.must.ownership=true}): a mutable object reached by two
 * processes is refused by name; an immutable value sent by message is not. Each test sets the flag itself (and
 * restores it), so the class passes whether or not the JVM was started with it.
 */
public class MpOwnershipCheckTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** A stop flag as servers have it: written by one process, polled by another. */
    static final class StopFlag {
        volatile boolean running;

        StopFlag() {
            running = true;
        }
    }

    /** A job sent by message: a record, all fields final. */
    public record Job(int n) implements MpMessage {}

    /** A ticket sent by message: a plain class whose final field the receiver reads directly. */
    public static final class Ticket implements MpMessage {
        public final int n;

        Ticket(int n) {
            this.n = n;
        }
    }

    /**
     * Main creates the flag; a worker process reads it.
     *
     * @param seen counts the worker's reads of a raised flag (no static state: a static initializer of a class
     *     instrumented by the agent runs before the runtime exists)
     */
    private static void sharedFlag(int[] seen) {
        StopFlag flag = new StopFlag();
        MpProcess.Handle w = MpProcess.spawn("worker", () -> {
            if (flag.running) {
                seen[0]++;
            }
        });
        w.await();
    }

    /** Main sends a job; a worker process receives it and reads its field. */
    private static void jobByMessage() {
        CommunicationModel m = CommunicationModel.P2P;
        MpProcess.Handle w = MpProcess.spawn("worker", () -> {
            Job j = (Job) Channel.recv(m);
            if (j.n() != 7) {
                throw new IllegalStateException("job " + j.n());
            }
        });
        Channel.send(m, w.tid(), new Job(7));
        w.await();
    }

    /**
     * Main makes a ticket and reads its final field, then sends it; a worker process receives it and reads the field
     * too. Both reads are from outside the ticket's class.
     */
    private static void ticketByMessage() {
        CommunicationModel m = CommunicationModel.P2P;
        MpProcess.Handle w = MpProcess.spawn("worker", () -> {
            Ticket t = (Ticket) Channel.recv(m);
            if (t.n != 7) {
                throw new IllegalStateException("ticket " + t.n);
            }
        });
        Ticket t = new Ticket(7);
        if (t.n != 7) {
            throw new IllegalStateException("ticket " + t.n);
        }
        Channel.send(m, w.tid(), t);
        w.await();
    }

    /** Main and a worker enter the monitor of one plain object; no field is touched. */
    private static void sharedMonitor() {
        Object lock = new Object();
        synchronized (lock) {
            lock.hashCode();
        }
        MpProcess.Handle w = MpProcess.spawn("worker", () -> {
            synchronized (lock) {
                lock.hashCode();
            }
        });
        w.await();
    }

    /** Main and a worker take one {@code ReentrantLock}. */
    private static void sharedReentrantLock() {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        lock.unlock();
        MpProcess.Handle w = MpProcess.spawn("worker", () -> {
            lock.lock();
            lock.unlock();
        });
        w.await();
    }

    /** A worker takes a monitor and a lock of its own, twice; nobody else touches them. */
    private static void ownLocks() {
        MpProcess.Handle w = MpProcess.spawn("worker", () -> {
            Object mon = new Object();
            ReentrantLock lock = new ReentrantLock();
            for (int i = 0; i < 2; i++) {
                synchronized (mon) {
                    lock.lock();
                    lock.unlock();
                }
            }
        });
        w.await();
    }

    private static JmcModelCheckerReport run(String flag, String name, Runnable body) throws Exception {
        String before = System.getProperty("jmc.must.ownership");
        System.setProperty("jmc.must.ownership", flag);
        try {
            JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType("must").numIterations(100).seed(1L).reportPath(REPORT_PATH).build());
            return checker.check(new JmcFunctionalTestTarget(name, body::run));
        } finally {
            if (before == null) {
                System.clearProperty("jmc.must.ownership");
            } else {
                System.setProperty("jmc.must.ownership", before);
            }
        }
    }

    /** With the check on, the worker's read of main's volatile flag is refused, naming class, field and both. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void sharedVolatileFlag_withCheck_isRefusedByName() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run("true", "shared-flag", () -> sharedFlag(new int[1])));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("ownership"), why);
        assertTrue(why.contains("MpOwnershipCheckTest$StopFlag.running"), why);
        assertTrue(why.contains("process worker") && why.contains("read"), why);
        assertTrue(why.contains("which process main"), why);
    }

    /** Without the check the same program runs, and the worker's read is not part of the search. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void sharedVolatileFlag_withoutCheck_runsSilently() throws Exception {
        int[] seen = new int[1];
        JmcModelCheckerReport r = run("false", "shared-flag-off", () -> sharedFlag(seen));
        assertEquals(1, r.getTotalIterations());
        assertEquals(1, seen[0]);
    }

    /** With the check on, a record sent by message and read by the receiver passes. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void recordSentByMessage_withCheck_passes() {
        JmcModelCheckerReport r = assertDoesNotThrow(() -> run("true", "job", MpOwnershipCheckTest::jobByMessage));
        assertEquals("processes are assumed to share nothing outside the API; this is checked only for the fields,"
                + " atomics and locks that the agent reports", r.getPremise());
        assertEquals(1, r.getTotalIterations());
    }

    /**
     * With the check on, a final field of another class read directly by the receiver is refused (a known limit:
     * finality is not looked up), and the message says to read it through a method of its class.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void finalFieldReadFromAnotherClass_withCheck_isRefused_namingTheWayOut() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run("true", "ticket", MpOwnershipCheckTest::ticketByMessage));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("MpOwnershipCheckTest$Ticket.n"), why);
        assertTrue(why.contains("process worker") && why.contains("read"), why);
        assertTrue(why.contains("read it through a method of its own class"), why);
    }

    /** With the check on, the worker entering a monitor main entered first is refused, naming both. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void sharedMonitor_withCheck_isRefused() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run("true", "shared-monitor", MpOwnershipCheckTest::sharedMonitor));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("ownership") && why.contains("monitor or lock"), why);
        assertTrue(why.contains("process worker") && why.contains("which process main took first"), why);
    }

    /** With the check on, the worker taking a {@code ReentrantLock} main took first is refused. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void sharedReentrantLock_withCheck_isRefused() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run("true", "shared-lock", MpOwnershipCheckTest::sharedReentrantLock));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("ownership") && why.contains("monitor or lock"), why);
        assertTrue(why.contains("process worker") && why.contains("which process main took first"), why);
    }

    /** With the check on, locks used by one process only pass. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void ownLocks_withCheck_pass() {
        JmcModelCheckerReport r = assertDoesNotThrow(() -> run("true", "own-locks", MpOwnershipCheckTest::ownLocks));
        assertEquals(1, r.getTotalIterations());
    }
    /**
     * {@code -Djmc.must.memory=true} without the agent's {@code readValues} option: a field read would keep the value
     * in memory, so program fields are not memory events; they stay under the ownership check, refused by name even
     * without {@code -Djmc.must.ownership}.
     */
    @Test
    public void memoryWithoutReadValues_fieldsStayUnderTheOwnershipCheck() throws Exception {
        String before = System.getProperty("jmc.must.memory");
        System.setProperty("jmc.must.memory", "true");
        Throwable thrown = null;
        try {
            run("false", "memory-without-readValues", () -> sharedFlag(new int[1]));
        } catch (Throwable t) {
            thrown = t;
        } finally {
            if (before == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", before);
            }
        }
        org.junit.jupiter.api.Assertions.assertNotNull(thrown, "refused");
        StringBuilder all = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            all.append(" | ").append(t.getMessage());
        }
        org.junit.jupiter.api.Assertions.assertTrue(all.toString().contains("ownership")
                && all.toString().contains("StopFlag.running"), all.toString());
    }
}
