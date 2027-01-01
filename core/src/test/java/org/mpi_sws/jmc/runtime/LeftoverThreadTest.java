package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.await;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.name;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.parkedRead;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.JmcObject;
import org.mpi_sws.jmc.api.util.concurrent.JmcFuture;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcScheduledFuture;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A {@link JmcThread} left over from iteration 0 of a check: it parks in a read when main ends the
 * iteration, is woken by the reset, records how, and then, released by the next iteration's main,
 * makes one runtime call and records its outcome. Each test names the outcome the fix gives; every
 * one of them differs when the check that gives it is removed.
 */
class LeftoverThreadTest {

    /** A call made by the leftover thread. */
    interface Call {
        void run() throws Exception;
    }

    /** One scenario: what the thread prepares while current, where it parks, what it calls later. */
    static final class Scenario {
        final RecStrategy strategy = new RecStrategy();
        final List<String> rec = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch woken = new CountDownLatch(1);
        final CountDownLatch go = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicReference<Throwable> uncaught = new AtomicReference<>();
        Call prepare = () -> {};
        Call parked = LeftoverSupport::parkedRead;
        Call action = () -> {};
        /** Run by the next iteration's main before it releases the thread. */
        Runnable beforeGo = () -> {};
        /** Run by the next iteration's main after the thread has ended. */
        Runnable afterEnd = () -> {};
        boolean installHandler;
        volatile JmcThread thread;
        volatile Long id;
        Throwable checkResult;

        Scenario run() {
            checkResult = LeftoverSupport.runCheck(2, strategy, iteration -> {
                if (iteration == 0) {
                    JmcThread t = new JmcThread(this::body);
                    t.setDaemon(true);
                    if (installHandler) {
                        t.setUncaughtExceptionHandler((th, e) -> uncaught.set(e));
                    }
                    thread = t;
                    id = t.getTaskId();
                    t.start();
                } else {
                    if (!await(woken)) {
                        rec.add("not woken");
                        return;
                    }
                    beforeGo.run();
                    go.countDown();
                    if (!await(done)) {
                        rec.add("not done");
                    }
                    if (!joinBounded(thread)) {
                        rec.add("thread alive");
                    }
                    afterEnd.run();
                }
            });
            return this;
        }

        private void body() {
            // Else the next execution would wait for this thread, which waits for the next execution.
            StartedThreads.forgetCaller();
            try {
                prepare.run();
            } catch (Exception e) {
                rec.add("prepare " + name(e));
            }
            strategy.preferMain = true;
            try {
                parked.run();
                rec.add("parked returned");
            } catch (Throwable x) {
                rec.add("woken " + name(x));
            }
            woken.countDown();
            if (!await(go)) {
                rec.add("no go");
                return;
            }
            try {
                action.run();
                rec.add("action returned");
            } catch (Throwable y) {
                rec.add("action " + name(y));
            }
            done.countDown();
        }
    }

    private static void assertRec(Scenario s, String... expected) {
        assertEquals(List.of(expected), new ArrayList<>(s.rec), "records of the leftover thread");
    }

    private static void assertNoEventOfTheThreadInIteration1(Scenario s) {
        assertTrue(s.strategy.eventsNaming(1, s.id).isEmpty(),
                "events of the leftover's id in iteration 1: " + s.strategy.eventsNaming(1, s.id));
    }

    // ---- the wake, the current-task lookup and the event update ----

    @Test
    @Timeout(120)
    void parkedReadEndsByTheExitAtTheReset() {
        Scenario s = new Scenario().run();
        assertNull(s.checkResult);
        assertRec(s, "woken LeftoverThreadExit", "action returned");
        assertNoEventOfTheThreadInIteration1(s);
    }

    /** Else the check, now in its next iteration, would end as not supported. */
    @Test
    @Timeout(120)
    void aRefusalIsNotRecorded() {
        Scenario s = new Scenario();
        AtomicReference<String> refused = new AtomicReference<>();
        s.action = () -> JmcRefusal.record("a call of the leftover thread");
        s.afterEnd = () -> refused.set(JmcRefusal.refused());
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
        assertNull(refused.get());
        assertNull(s.checkResult);
    }

    @Test
    @Timeout(120)
    void constructingAThreadWithAnIdEnds() {
        Scenario s = new Scenario();
        s.action = () -> new JmcThread(() -> {}, 99L);
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void finishOfABodyThatSwallowedTheExitReachesNoStrategy() {
        Scenario s = new Scenario();
        s.installHandler = true;
        s.run();
        assertNull(s.checkResult);
        assertNoEventOfTheThreadInIteration1(s);
    }

    @Test
    @Timeout(120)
    void ownRunEndsSilently() {
        Scenario s = new Scenario();
        s.installHandler = true;
        s.run();
        assertNull(s.uncaught.get(), "throwable that left the thread's run()");
        assertFalse(s.thread.isAlive());
    }

    @Test
    @Timeout(120)
    void inlineRunOfAThreadObjectRethrowsTheExitToTheCaller() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> inner = new AtomicReference<>();
        // made by the next iteration's main: an object of the current generation
        s.beforeGo = () -> inner.set(new JmcThread(() -> {}));
        s.action = () -> inner.get().run();
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void tryWithResourcesKeepsTheExit() {
        Scenario s = new Scenario();
        s.parked = () -> {
            try (Closer c = new Closer()) {
                parkedRead();
            } catch (LeftoverThreadExit x) {
                // close() raised a second exit, attached to the first as suppressed
                Throwable[] sup = x.getSuppressed();
                s.rec.add("suppressed " + sup.length + (sup.length == 1 ? " " + name(sup[0]) : ""));
                throw x;
            }
        };
        s.run();
        assertRec(s, "suppressed 1 LeftoverThreadExit", "woken LeftoverThreadExit", "action returned");
    }

    /** A resource whose close() makes a runtime call. */
    static final class Closer implements AutoCloseable {
        @Override
        public void close() {
            JmcRuntimeUtils.writeEventWithoutYield(FIELD, 1, LeftoverSupport.OWNER, "closed", "I");
        }
    }

    private static final Object FIELD = new Object();

    // ---- the leftover's own old thread object ----

    @Test
    @Timeout(120)
    void startOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> own.get().start();
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void joinOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> own.get().join1();
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void inlineRunOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> own.get().run();
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void futureOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> new JmcFuture<>(own.get());
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void futureWithAResultOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> new JmcFuture<>(own.get(), "r");
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void scheduledFutureOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> new JmcScheduledFuture<>(own.get());
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void scheduledFutureWithAResultOfItsOwnOldObjectEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcThread> own = new AtomicReference<>();
        s.prepare = () -> own.set(new JmcThread(() -> {}));
        s.action = () -> new JmcScheduledFuture<>(own.get(), "r");
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    // ---- synchronized store and class registrations ----

    @Test
    @Timeout(120)
    void syncMethodLockEnds() {
        Scenario s = new Scenario();
        Object o = new Object();
        s.action = () -> JmcRuntimeUtils.syncMethodLock(o);
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void syncMethodLockOfAClassEnds() {
        Scenario s = new Scenario();
        s.action = () -> JmcRuntimeUtils.syncMethodLock(LeftoverThreadTest.class);
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void syncMethodUnlockOfAClassReturns() {
        Scenario s = new Scenario();
        s.action = () -> JmcRuntimeUtils.syncMethodUnLock(LeftoverThreadTest.class);
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action returned");
    }

    @Test
    @Timeout(120)
    void syncBlockLockEndsWithoutAStoreEntry() {
        Scenario s = new Scenario();
        Object o = new Object();
        AtomicInteger before = new AtomicInteger(-1);
        AtomicInteger after = new AtomicInteger(-1);
        s.action = () -> JmcRuntimeUtils.syncBlockLock(o);
        s.beforeGo = () -> before.set(JmcRuntimeUtils.syncLockStoreSizeForTest());
        s.afterEnd = () -> after.set(JmcRuntimeUtils.syncLockStoreSizeForTest());
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
        assertEquals(before.get(), after.get(), "locks in the store");
    }

    @Test
    @Timeout(120)
    void askingForTheHolderOfALockEnds() {
        Scenario s = new Scenario();
        AtomicReference<JmcReentrantLock> lock = new AtomicReference<>();
        s.prepare = () -> lock.set(new JmcReentrantLock());
        s.action = () -> lock.get().isHeldByCurrentThread();
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
        assertNoEventOfTheThreadInIteration1(s);
    }

    /** A step that is no event is not counted for the execution under way. */
    @Test
    @Timeout(120)
    void countingAStepEnds() {
        Scenario s = new Scenario();
        s.action = JmcRuntime::countStep;
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void notifyEnds() {
        Scenario s = new Scenario();
        Object o = new Object();
        s.action = () -> JmcObject.objectNotify(o);
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void syncMethodUnlockReturns() {
        Scenario s = new Scenario();
        Object o = new Object();
        s.action = () -> JmcRuntimeUtils.syncMethodUnLock(o);
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action returned");
    }

    @Test
    @Timeout(120)
    void syncBlockUnlockReturnsWithoutAStoreEntry() {
        Scenario s = new Scenario();
        Object o = new Object();
        AtomicInteger before = new AtomicInteger(-1);
        AtomicInteger after = new AtomicInteger(-1);
        s.action = () -> JmcRuntimeUtils.syncBlockUnLock(o);
        s.beforeGo = () -> before.set(JmcRuntimeUtils.syncLockStoreSizeForTest());
        s.afterEnd = () -> after.set(JmcRuntimeUtils.syncLockStoreSizeForTest());
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action returned");
        assertEquals(before.get(), after.get(), "locks in the store");
    }

    @Test
    @Timeout(120)
    void unlockOfAHeldLockReturnsAndFreesIt() throws Exception {
        Scenario s = new Scenario();
        AtomicReference<JmcReentrantLock> lock = new AtomicReference<>();
        s.prepare = () -> {
            JmcReentrantLock l = new JmcReentrantLock();
            l.lock();
            lock.set(l);
        };
        s.action = () -> lock.get().unlock();
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action returned");
        Field token = JmcReentrantLock.class.getDeclaredField("token");
        token.setAccessible(true);
        assertEquals(0, token.getInt(lock.get()), "token after the unlock");
    }

    /** A class registered by no one else. */
    static final class RegisteredByNoOne {
        /** The agent would add it. */
        static void $staticInitExplicit() {}
    }

    @Test
    @Timeout(120)
    void staticInitRegistrationDoesNotEndTheInitializer() {
        Scenario s = new Scenario();
        s.action = () -> JmcRuntimeUtils.registerStaticInitializedClass(RegisteredByNoOne.class);
        s.run();
        // The initializer makes this call last: if it threw, the class would be lost.
        assertRec(s, "woken LeftoverThreadExit", "action returned");
        assertTrue(JmcRuntimeUtils.isStaticInitRegisteredForTest(RegisteredByNoOne.class));
    }

    /** Set by the static initialiser of {@link InitialisedByNoOne}. */
    static final class InitFlag {
        static volatile boolean ran;
    }

    /** A class initialised by no one else; its field is no executor. */
    static final class InitialisedByNoOne {
        static final Object FIELD;

        static {
            InitFlag.ran = true;
            FIELD = new Object();
        }
    }

    @Test
    @Timeout(120)
    void staticExecutorRegistrationReturnsWithoutInitialisingTheClass() {
        Scenario s = new Scenario();
        s.action = () -> JmcRuntimeUtils.registerStaticExecutorField(
                LeftoverThreadTest.class.getName() + "$InitialisedByNoOne", "FIELD");
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action returned");
        assertFalse(InitFlag.ran, "the class initialiser ran on the leftover thread");
    }

    // ---- methods called by reflection ----

    /** A class whose generated identity methods make a runtime call. */
    public static final class Reflective {
        public int jmcHashCode() {
            parkedRead();
            return 0;
        }

        public String jmcToString() {
            parkedRead();
            return "";
        }

        public boolean jmcEquals(Object other) {
            parkedRead();
            return false;
        }

        public Object clone__jmc__() {
            parkedRead();
            return null;
        }

        private void finalize__jmc__() {
            parkedRead();
        }
    }

    /** A class whose public clone() makes a runtime call. */
    public static final class PlainClone {
        @Override
        public Object clone() {
            parkedRead();
            return null;
        }
    }

    private static void reflective(Call call) {
        Scenario s = new Scenario();
        s.action = call;
        s.run();
        assertRec(s, "woken LeftoverThreadExit", "action LeftoverThreadExit");
    }

    @Test
    @Timeout(120)
    void hashCodeByReflectionKeepsTheExit() {
        reflective(() -> JmcObject.handleHashCode(new Reflective()));
    }

    @Test
    @Timeout(120)
    void toStringByReflectionKeepsTheExit() {
        reflective(() -> JmcObject.handleToString(new Reflective()));
    }

    @Test
    @Timeout(120)
    void equalsByReflectionKeepsTheExit() {
        reflective(() -> JmcObject.handleEquals(new Reflective(), null));
    }

    @Test
    @Timeout(120)
    void generatedCloneByReflectionKeepsTheExit() {
        reflective(() -> JmcObject.handleClone(new Reflective()));
    }

    @Test
    @Timeout(120)
    void plainCloneByReflectionKeepsTheExit() {
        reflective(() -> JmcObject.handleClone(new PlainClone()));
    }

    @Test
    @Timeout(120)
    void finalizeByReflectionKeepsTheExit() {
        reflective(() -> JmcObject.handleFinalize(new Reflective()));
    }

    // ---- order of the advance ----

    @Test
    @Timeout(120)
    void strategyResetSeesTheNewGeneration() {
        RecStrategy s = new RecStrategy();
        assertNull(LeftoverSupport.runCheck(2, s, i -> {}));
        long g0 = s.generationAtStart;
        assertEquals(List.of(g0 + 1, g0 + 2), new ArrayList<>(s.generationAtReset));
        assertEquals(g0 + 3, s.generationAtTeardown);
    }

    @Test
    @Timeout(120)
    void taskManagerResetAtTearDownSeesTheNewGeneration() {
        RecStrategy s = new RecStrategy();
        assertNull(LeftoverSupport.runCheck(1, s, i -> {}));
        assertEquals(Generation.current(), JmcRuntime.taskManagerForTest().lastResetGenerationForTest);
    }
}
