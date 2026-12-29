package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.ArrayList;
import java.util.List;

/**
 * The {@code mp-state} strategy selected by its name, as an ordinary {@code @JmcCheck} test: the class is
 * instrumented by the agent, and the strategy runs with its default options.
 *
 * <p><b>The iteration counts.</b> By default each process runs to its next receive or {@code MBOX} send, the search
 * decides one delivery or one such send at a time, and an iteration ends at a final state or at a state visited
 * before. Every new state is entered by one step of an iteration, and every other step into a state ends an
 * iteration. So a program with S states and T steps between them takes {@code T - (S - 1)} iterations that end at a
 * visited state, plus one for each final state. {@code @JmcExpectExecutions} compares the number of iterations,
 * without the blocked ones; no program here blocks. Every budget is far above the count, so reaching the count
 * means that the search ended by itself.
 *
 * <p>The communication model is a local variable, not a static field: a static initializer of a class instrumented
 * by the agent runs before the runtime exists.
 */
public class MpStateCheckTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** A deposit of {@code amount}. */
    public record Deposit(int amount) implements MpMessage {}

    /** A withdrawal of {@code amount}. */
    public record Withdraw(int amount) implements MpMessage {}

    /** A numbered note. */
    public record Note(int n) implements MpMessage {}

    /** A table of squares, filled when the class is first used: by a process, during the check. */
    private static final class Squares {
        static int[] table = new int[4];
        static int filled;

        static {
            // The runtime runs this block again before each later iteration, so the count must start here.
            filled = 0;
            for (int i = 0; i < table.length; i++) {
                table[i] = i * i;
                filled++;
            }
        }
    }

    /** An object with a field that is not final, so that the agent reports its reads. */
    private static final class Box {
        int v;
    }

    /**
     * A static field that is no constant. The class has a static initializer that assigns it, so the runtime gives it
     * its initial value again before each execution, and the strategy accepts writes to it.
     */
    private static final class Wanted {
        static int n = Integer.parseInt("0");
    }

    // ------------------------------------------------------------------ programs

    /**
     * An account that starts at 0: main receives a deposit and a withdrawal of 10, sent by two processes, in either
     * order, and asserts after each one that the balance is not negative when {@code check} is set.
     */
    private static void account(CommunicationModel m, boolean check) {
        Tid account = MpProcess.self();
        MpProcess.Handle a = MpProcess.spawn("depositor", () -> Channel.send(m, account, new Deposit(10)));
        MpProcess.Handle b = MpProcess.spawn("withdrawer", () -> Channel.send(m, account, new Withdraw(10)));

        int balance = 0;
        for (int i = 0; i < 2; i++) {
            MpMessage msg = Channel.recv(m);
            balance += msg instanceof Deposit d ? d.amount() : -((Withdraw) msg).amount();
            if (check) {
                assertTrue(balance >= 0, "the balance went negative");
            }
        }
        a.await();
        b.await();
    }

    /**
     * A relay: process a sends note 1 to main and then note 0 to process b, which then sends note 2 to main. Main
     * asserts that it receives note 1 before note 2.
     */
    private static void relay(CommunicationModel m) {
        Tid main = MpProcess.self();
        MpProcess.Handle b = MpProcess.spawn("b", () -> {
            Channel.recv(m);
            Channel.send(m, main, new Note(2));
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> {
            Channel.send(m, main, new Note(1));
            Channel.send(m, b.tid(), new Note(0));
        });
        int first = ((Note) Channel.recv(m)).n();
        int second = ((Note) Channel.recv(m)).n();
        assertTrue(first == 1 && second == 2, "note " + first + " before note " + second);
        a.await();
        b.await();
    }

    /**
     * Two processes each add one to a shared register, in one operation or by a read and a write; main then asserts
     * that the value is 2.
     */
    private static void counter(boolean atomic) {
        AtomicInteger c = AtomicInteger.create(0);
        Runnable add = () -> {
            if (atomic) {
                c.getAndIncrement();
            } else {
                int v = c.get();
                c.set(v + 1);
            }
        };
        MpProcess.Handle a = MpProcess.spawn("a", add);
        MpProcess.Handle b = MpProcess.spawn("b", add);
        a.await();
        b.await();
        assertEquals(2, c.get(), "an update was lost");
    }

    // ------------------------------------------------------------------ the account

    /**
     * Without the assertion: after the first message (2 choices) the second is the only one left, and the two orders
     * end in different states. States 5, steps 4: no iteration ends at a visited state; 2 final states, 2 iterations.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(2)
    @SuppressWarnings("checkstyle:MethodName")
    public void account_underMpState_exploresBothOrders() {
        account(CommunicationModel.P2P, false);
    }

    /** The order in which the withdrawal arrives first fails main's assertion, in the second iteration at most. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectAssertionFailure
    @SuppressWarnings("checkstyle:MethodName")
    public void account_underMpState_findsNegativeBalance() {
        account(CommunicationModel.P2P, true);
    }

    /**
     * The corrected account: main takes the deposit first, by its type, and then the withdrawal, so the balance is
     * never negative. Each receive has one message to read: 1 iteration.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(1)
    @SuppressWarnings("checkstyle:MethodName")
    public void accountDepositFirst_underMpState_passes() {
        CommunicationModel m = CommunicationModel.P2P;
        Tid account = MpProcess.self();
        MpProcess.Handle a = MpProcess.spawn("depositor", () -> Channel.send(m, account, new Deposit(10)));
        MpProcess.Handle b = MpProcess.spawn("withdrawer", () -> Channel.send(m, account, new Withdraw(10)));
        int balance = Channel.recv(m, Deposit.class).amount();
        assertTrue(balance >= 0, "the balance went negative");
        balance -= Channel.recv(m, Withdraw.class).amount();
        assertTrue(balance >= 0, "the balance went negative");
        a.await();
        b.await();
    }

    /**
     * Visited states end iterations: four processes each deposit 10. Main cannot tell equal deposits apart, so a
     * state is the set of processes whose deposit was read: 2^4 = 16 states, each with one step per deposit still
     * pending, 4 x 2^3 = 32 steps. 32 - 15 = 17 iterations end at a visited state and 1 at the final state: 18,
     * where the executions are 4! = 24.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(18)
    @SuppressWarnings("checkstyle:MethodName")
    public void equalDeposits_underMpState_visitEachStateOnce() {
        CommunicationModel m = CommunicationModel.P2P;
        Tid account = MpProcess.self();
        List<MpProcess.Handle> depositors = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            depositors.add(MpProcess.spawn("depositor" + i, () -> Channel.send(m, account, new Deposit(10))));
        }
        int balance = 0;
        for (int i = 0; i < 4; i++) {
            balance += Channel.recv(m, Deposit.class).amount();
        }
        for (MpProcess.Handle h : depositors) {
            h.await();
        }
        assertEquals(40, balance, "final balance");
    }

    // ------------------------------------------------------------------ causal delivery and mailboxes

    /** Under {@code P2P} the notes come from different senders, so note 2 may be received first: the relay fails. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectAssertionFailure
    @SuppressWarnings("checkstyle:MethodName")
    public void relay_p2p_underMpState_findsOvertaking() {
        relay(CommunicationModel.P2P);
    }

    /**
     * Under {@code CD} note 1 causally precedes note 2, so main reads note 1 first: the relay passes. The steps are
     * b's receive, main's first receive (independent of it), and main's second, after both: 5 states, 5 steps, so 1
     * iteration ends at a visited state and 1 at the final state. The first {@code CD} send ends one more iteration,
     * from which the search starts again with causal clocks: 3 iterations.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(3)
    @SuppressWarnings("checkstyle:MethodName")
    public void relay_cd_underMpState_passes() {
        relay(CommunicationModel.CD);
    }

    /**
     * Under {@code MBOX} main reads in the order of the sends, and note 1 is sent before note 2: the relay passes. The
     * sends are steps too. The chain a sends 1, a sends 0, b receives, b sends 2 has 5 positions; main has read
     * nothing at any of them (5 states, 4 steps), or note 1 at the last four (4 states, 3 steps, and 4 steps into
     * them), or both notes at the last (1 state, 1 step). States 10, steps 12: 3 iterations end at a visited state
     * and 1 at the final state, 4 iterations.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(4)
    @SuppressWarnings("checkstyle:MethodName")
    public void relay_mbox_underMpState_passes() {
        relay(CommunicationModel.MBOX);
    }

    /** The two senders of the account are independent, so a mailbox may hold the withdrawal first: the check fails. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectAssertionFailure
    @SuppressWarnings("checkstyle:MethodName")
    public void account_mbox_underMpState_findsNegativeBalance() {
        account(CommunicationModel.MBOX, true);
    }

    // ------------------------------------------------------------------ a shared object

    /**
     * Two atomic increments. The register is a daemon process, so the test runs its main body through
     * {@code MpProcess.runMain}; {@code @JmcCheck} calls the method as it is. The register takes one of the two
     * requests first (2 choices). Then the first caller's reply (1 step) is independent of the second request and its
     * reply (2 steps): 6 states, 7 steps, so 2 iterations end at a visited state and 1 at the end, where main's read
     * follows alone. The two orders share no state after the first choice: 2 x 3 = 6 iterations.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(6)
    @SuppressWarnings("checkstyle:MethodName")
    public void atomicCounter_underMpState_passes() {
        MpProcess.runMain(() -> counter(true));
    }

    /** With a separate read and write, both processes may read 0, and main then reads 1. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectAssertionFailure
    @SuppressWarnings("checkstyle:MethodName")
    public void readThenWriteCounter_underMpState_findsLostUpdate() {
        MpProcess.runMain(() -> counter(false));
    }

    /**
     * The atomic counter without {@code MpProcess.runMain}: a program with daemons must end through it, so the check
     * fails with a message that names it. A plain test driving the checker, because the failure is not an assertion
     * error.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void atomicCounter_withoutRunMain_underMpState_isRefused() throws Exception {
        JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("mp-state").numIterations(100).seed(1L).reportPath(REPORT_PATH).build());
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> checker.check(new JmcFunctionalTestTarget("counter-without-runMain", () -> counter(true))));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("daemons were spawned") && why.contains("MpProcess.runMain"), why);
    }

    // ------------------------------------------------------------------ memory and static initializers

    /**
     * Three processes each send main one square, read from a class whose static initializer runs when the first of
     * them uses it, in the first iteration only. Main receives 1, 4 and 9 in any order. Its state is the sequence
     * received so far, so no two paths meet: 1 + 3 + 6 + 6 = 16 states, 15 steps, 6 final states: 6 iterations.
     */
    @RefusedAtFirstUse("Squares")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void staticTable_underMpState_isFilledDuringTheCheck() throws Exception {
        JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("mp-state").numIterations(100).seed(1L).reportPath(REPORT_PATH).build());
        var report = checker.check(new JmcFunctionalTestTarget("static-table", MpStateCheckTest::squares));
        assertEquals(6, report.getTotalIterations(), "iterations");
        assertEquals(0, report.getBlockedIterations(), "blocked iterations");
    }

    /** Main receives one square from each of three processes and checks their sum and the table. */
    private static void squares() {
        CommunicationModel m = CommunicationModel.P2P;
        Tid main = MpProcess.self();
        List<MpProcess.Handle> senders = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            int index = i;
            senders.add(MpProcess.spawn("s" + i, () -> Channel.send(m, main, new Note(Squares.table[index]))));
        }
        int sum = 0;
        for (int i = 0; i < 3; i++) {
            sum += Channel.recv(m, Note.class).n();
        }
        for (MpProcess.Handle h : senders) {
            h.await();
        }
        assertEquals(14, sum, "sum of the squares");
        assertEquals(4, Squares.filled, "entries filled");
    }

    /** Reads a field of {@code box}; returns -1 if there is no box. */
    private static int read(Box box) {
        try {
            return box.v;
        } catch (NullPointerException e) {
            return -1;
        }
    }

    /**
     * A process reads a field through a null reference, catches the exception, and then receives or chooses. The agent
     * reports the read before it is made, so the event has no pause after it; the next request must be answered as
     * usual. The process receives two notes in either order, then chooses one of 2: 1 + 2 + 2 + 4 = 9 states, 8
     * steps, 4 final states: 4 iterations, as without the reads.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(4)
    @SuppressWarnings("checkstyle:MethodName")
    public void readThroughNull_underMpState_changesNothing() {
        CommunicationModel m = CommunicationModel.P2P;
        MpProcess.Handle r = MpProcess.spawn("r", () -> {
            int failed = read(null);
            int first = Channel.recv(m, Note.class).n();
            failed += read(null);
            int second = Channel.recv(m, Note.class).n();
            failed += read(null);
            int chosen = Nondet.chooseIndex(2);
            assertEquals(-3, failed, "reads that failed");
            assertEquals(3, first + second, "sum of the notes");
            assertTrue(chosen == 0 || chosen == 1, "chosen " + chosen);
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(m, r.tid(), new Note(1)));
        MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(m, r.tid(), new Note(2)));
        r.await();
        a.await();
        b.await();
    }

    // ------------------------------------------------------------------ guards

    /**
     * A guard that uses its argument, through a record accessor, and a captured local variable. Main asks for note 2
     * and then takes the note that is left: each receive has one message to read, 1 iteration.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "mp-state", numIterations = 100)
    @JmcExpectExecutions(1)
    @SuppressWarnings("checkstyle:MethodName")
    public void guardOnArgumentAndLocal_underMpState_passes() {
        CommunicationModel m = CommunicationModel.P2P;
        Tid main = MpProcess.self();
        MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(m, main, new Note(1)));
        MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(m, main, new Note(2)));
        // A method's result and not a constant, so that the guard captures the variable.
        int asked = Integer.parseInt("2");
        int first = Channel.recv(m, Note.class, note -> note.n() == asked).n();
        int second = Channel.recv(m, Note.class).n();
        assertTrue(first == 2 && second == 1, "note " + first + " before note " + second);
        a.await();
        b.await();
    }

    /** Checks {@code body}, whose guard reads memory: the run must fail with a message that names main's receive. */
    private static void assertGuardRefused(String name, Runnable body) throws Exception {
        JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyType("mp-state").numIterations(100).seed(1L).reportPath(REPORT_PATH).build());
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> checker.check(new JmcFunctionalTestTarget(name, body::run)));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("the guard of a receive of task 1 failed"), why);
    }

    /**
     * A guard that reads an enum constant. The guard runs on the checker's own thread, where the event of the read has
     * no task: the run fails, although the guard is true for the message.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void guardOnEnumConstant_underMpState_fails() throws Exception {
        assertGuardRefused("guard-enum-constant", () -> {
            CommunicationModel m = CommunicationModel.P2P;
            Tid main = MpProcess.self();
            MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(m, main, new Note(1)));
            Channel.recv(m, msg -> m == CommunicationModel.P2P);
            a.await();
        });
    }

    /** A guard that reads a static field that is no constant; the run fails as for an enum constant. */
    @RefusedAtFirstUse("Wanted")
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void guardOnStaticField_underMpState_fails() throws Exception {
        assertGuardRefused("guard-static-field", () -> {
            Wanted.n = 1;
            CommunicationModel m = CommunicationModel.P2P;
            Tid main = MpProcess.self();
            MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(m, main, new Note(1)));
            Channel.recv(m, Note.class, note -> note.n() == Wanted.n);
            a.await();
        });
    }
}
