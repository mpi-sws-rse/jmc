package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S1CaughtRefusalTest.REFUSED;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.JmcObject;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A refused symbolic condition and the locks of {@code trust}: a deadlock ends only the execution, and the check goes
 * on, but not if the program asked for a condition before the deadlock. Of a condition and what {@code trust} does not
 * support about locks and joins, the first one that the program did is reported.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1DeadlockTest {

    private static final List<String> TRUST =
            List.of("trust", "trust-estimation", "wg-trust-estimation", "testor");
    private static final String AGAIN = "not supported: taking a lock or monitor again while holding it, under trust";
    private static final String WAIT = "not supported: java.lang.Object.wait() under an estimator of trust";
    private static final String JOIN =
            "not supported: joining a thread whose start is not ordered before the join, under trust";

    /**
     * The exception of a check or {@code null}, and whether the check ended with it in a deadlock. The second is false
     * after a check that ended because no execution was left: the strategy has looked for the next one before.
     */
    private record Result(Throwable thrown, boolean deadlock) {
        String text() {
            return S1RefusalTest.chain(thrown) + ", in a deadlock: " + deadlock;
        }

        boolean names(String what) {
            return S1RefusalTest.chain(thrown).contains(what);
        }
    }

    private static Result check(String strategy, int iterations, String what, Runnable program) {
        SchedulingStrategy[] made = new SchedulingStrategy[1];
        Throwable thrown = null;
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random").strategyConstructor(c -> {
                try {
                    return made[0] = SchedulingStrategyFactory.createSchedulingStrategy(strategy, c);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).numIterations(iterations).budget(3).seed(5L).reportPath("build/test-results/s1-deadlock").build())
                    .check(new JmcFunctionalTestTarget("deadlock", program::run));
        } catch (Throwable t) {
            thrown = t;
        }
        Result r = new Result(thrown, made[0].endedInDeadlock());
        System.out.println("S1 deadlock: " + strategy + ", " + what + ": " + r.text());
        return r;
    }

    private static void refused() {
        if (!S1CaughtRefusalTest.caught()) {
            throw new IllegalStateException("the condition was answered");
        }
    }

    /**
     * Asks for a condition and counts the refusals. For the places where an exception of the program does not reach the
     * result of the check, so that the count must be tested outside the program.
     */
    private static void refused(AtomicInteger refusals) {
        if (S1CaughtRefusalTest.caught()) {
            refusals.incrementAndGet();
        }
    }

    private static void join(JmcThread... threads) {
        for (JmcThread t : threads) {
            try {
                t.join1();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Two threads take two locks in opposite orders. The flags are not seen by the strategy. The thread that gets its
     * first lock while the other one holds its own knows that the execution will deadlock.
     *
     * @param certain what that thread does then, before it asks for its second lock
     */
    private static void opposite(Runnable certain) {
        JmcReentrantLock[] locks = {new JmcReentrantLock(), new JmcReentrantLock()};
        AtomicInteger[] holds = {new AtomicInteger(), new AtomicInteger()};
        JmcThread[] threads = new JmcThread[2];
        for (int i = 0; i < 2; i++) {
            int mine = i;
            int other = 1 - i;
            threads[i] = new JmcThread(() -> {
                locks[mine].lock();
                holds[mine].set(1);
                if (holds[other].get() == 1) {
                    certain.run();
                }
                locks[other].lock();
                locks[other].unlock();
                holds[mine].set(0);
                locks[mine].unlock();
            });
        }
        for (JmcThread t : threads) {
            t.start();
        }
        join(threads);
    }

    /** The control: the executions that deadlock are reached, and without a condition they do not end the check. */
    @Test
    void control_aDeadlockAlone_isNoError() {
        List<String> wrong = new ArrayList<>();
        for (String s : TRUST) {
            AtomicInteger deadlocks = new AtomicInteger();
            Result r = check(s, 60, "no condition", () -> opposite(deadlocks::incrementAndGet));
            if (r.thrown() != null || deadlocks.get() == 0) {
                wrong.add(s + ", deadlocks " + deadlocks + ": " + r.text());
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** The condition is refused and caught only in an execution that then deadlocks: the check fails with it. */
    @Test
    void refusalBeforeTheDeadlock_isReported() {
        List<String> wrong = new ArrayList<>();
        for (String s : TRUST) {
            AtomicInteger asked = new AtomicInteger();
            Result r = check(s, 60, "a condition, then a deadlock", () -> opposite(() -> {
                asked.incrementAndGet();
                refused();
            }));
            if (!r.names(REFUSED) || !r.deadlock() || asked.get() != 1) {
                wrong.add(s + ", asked " + asked + ": " + r.text());
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /**
     * What main does when it is stopped after a deadlock is not part of the execution: a condition gets no answer, and
     * the check does not fail for it.
     */
    @Test
    void conditionAfterTheDeadlock_isIgnored() {
        AtomicInteger asked = new AtomicInteger();
        AtomicInteger refusals = new AtomicInteger();
        Result r = check("trust", 60, "a condition after the deadlock", () -> {
            JmcReentrantLock a = new JmcReentrantLock();
            JmcReentrantLock b = new JmcReentrantLock();
            JmcThread t = new JmcThread(() -> {
                b.lock();
                a.lock();
                a.unlock();
                b.unlock();
            });
            t.start();
            a.lock();
            try {
                b.lock();
                b.unlock();
                a.unlock();
            } finally {
                if (JmcRuntime.strategy().endedInDeadlock()) {
                    asked.incrementAndGet();
                    refused(refusals);
                }
            }
            join(t);
        });
        assertNull(r.thrown(), r.text());
        assertTrue(asked.get() > 0, "no deadlock");
        assertEquals(asked.get(), refusals.get(), "a condition after a deadlock was answered");
    }

    /**
     * A lock taken twice, or a wait, and a condition: the first refusal is reported. The estimators refuse the wait.
     * {@code trust} supports it: nobody notifies the only thread, so the execution ends in a deadlock. A condition
     * before the wait is reported, and one after it is not part of the execution.
     */
    @Test
    void ofALockAndACondition_theFirstRefusalIsReported() {
        List<String> wrong = new ArrayList<>();
        for (String s : TRUST) {
            AtomicInteger refusals = new AtomicInteger();
            Result again = check(s, 3, "a condition, then a lock taken twice", () -> {
                JmcReentrantLock a = new JmcReentrantLock();
                a.lock();
                refused(refusals);
                a.lock();
            });
            if (again.names(AGAIN) || !again.names(REFUSED) || again.deadlock() || refusals.get() != 1) {
                wrong.add(s + ", refusals " + refusals + ": " + again.text());
            }
            for (boolean first : new boolean[] {true, false}) {
                refusals.set(0);
                boolean supported = s.equals("trust");
                AtomicInteger waits = new AtomicInteger();
                AtomicInteger deadlocks = new AtomicInteger();
                Result wait = check(s, 3, "a wait " + (first ? "after" : "before") + " a condition", () -> {
                    Object monitor = new Object();
                    JmcRuntimeUtils.syncBlockLock(monitor);
                    if (first) {
                        refused(refusals);
                    }
                    try {
                        JmcObject.objectWait(monitor);
                    } catch (RuntimeException | InterruptedException e) {
                        waits.incrementAndGet();
                        if (JmcRuntime.strategy().endedInDeadlock()) {
                            deadlocks.incrementAndGet();
                        }
                    }
                    if (!first) {
                        refused(refusals);
                    }
                    JmcRuntimeUtils.syncBlockUnLock(monitor);
                });
                boolean right = first ? wait.names(REFUSED) && !wait.names(WAIT)
                        : supported ? wait.thrown() == null : wait.names(WAIT) && !wait.names(REFUSED);
                if (!right || refusals.get() != 1 || waits.get() != 1
                        || deadlocks.get() != (supported ? 1 : 0)) {
                    wrong.add(s + ", refusals " + refusals + ", waits that ended " + waits + ", in a deadlock "
                            + deadlocks + ": " + wait.text());
                }
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** A join that can come before the start, and a condition: the first refusal is reported. */
    @Test
    void ofAJoinAndACondition_theFirstRefusalIsReported() {
        List<String> wrong = new ArrayList<>();
        for (String s : TRUST) {
            AtomicInteger refusals = new AtomicInteger();
            Result never = check(s, 3, "a condition, then a join of a thread that nobody starts", () -> {
                refused(refusals);
                join(new JmcThread(() -> { }));
            });
            Result other = check(s, 3, "a condition, then a join of a thread that another one starts", () -> {
                JmcThread b = new JmcThread(() -> { });
                JmcThread a = new JmcThread(b::start);
                a.start();
                refused(refusals);
                join(b, a);
            });
            for (Result r : List.of(never, other)) {
                if (r.names(JOIN) || !r.names(REFUSED)) {
                    wrong.add(s + ": " + r.text());
                }
            }
            Result before = check(s, 3, "a join of a thread that nobody starts, then a condition", () -> {
                try {
                    join(new JmcThread(() -> { }));
                } catch (RuntimeException e) {
                    refused(refusals);
                }
            });
            if (!before.names(JOIN) || before.names(REFUSED)) {
                wrong.add(s + ": " + before.text());
            }
            if (refusals.get() != 3) {
                wrong.add(s + ", refusals " + refusals);
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }

    /** Where a join of a thread that is not started returns at once, the condition asked before it is reported. */
    @Test
    void aJoinBeforeTheStart_doesNotHideTheCondition() {
        List<String> wrong = new ArrayList<>();
        for (String s : List.of("random", "pct")) {
            AtomicInteger returned = new AtomicInteger();
            Result r = check(s, 1, "a condition, then a join that returns at once", () -> {
                refused();
                join(new JmcThread(() -> { }));
                returned.incrementAndGet();
            });
            if (!r.names(REFUSED) || returned.get() != 1) {
                wrong.add(s + ", returned " + returned + ": " + r.text());
            }
        }
        S1CaughtRefusalTest.report(wrong);
    }
}
