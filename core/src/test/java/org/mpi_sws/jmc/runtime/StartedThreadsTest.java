package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/** The wait of the end of a check for the threads it has released, and its limit. */
@Timeout(60)
class StartedThreadsTest {

    private final long before = StartedThreads.waitMillis();
    private final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void restore() {
        release.countDown();
        StartedThreads.setWaitMillis(before);
        StartedThreads.awaitEnd();
    }

    private static void await(CountDownLatch latch) {
        while (true) {
            try {
                latch.await();
                return;
            } catch (InterruptedException e) {
                // waits on
            }
        }
    }

    /** Starts a thread that is kept and waits for {@link #release}. */
    private Thread held() {
        Thread t = new Thread(() -> await(release), "held");
        t.start();
        StartedThreads.keep(t);
        return t;
    }

    /** A worker of a pool of the JDK that runs the body of a process goes on after it. */
    @Test
    void aWorkerOfAnOrdinaryPoolIsNotKept() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(
                            () ->
                                    StartedThreads.note(
                                            new JmcRuntimeEvent.Builder()
                                                    .type(JmcRuntimeEvent.Type.START_EVENT)
                                                    .taskId(2L)
                                                    .build()))
                    .get();
            StartedThreads.setWaitMillis(0);
            assertEquals(List.of(), StartedThreads.awaitEnd());
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void aNegativeLimitIsNoWait() {
        Thread t = held();
        StartedThreads.setWaitMillis(Long.MIN_VALUE);
        assertEquals(List.of(t), StartedThreads.awaitEnd());
    }

    /** A thread that was told to end as often as is allowed, and then runs the rest. */
    private static Thread toldToEnd(Runnable rest) throws InterruptedException {
        CountDownLatch told = new CountDownLatch(1);
        Thread t =
                new Thread(
                        () -> {
                            for (int i = 0; i < StartedThreads.MAX_EXITS; i++) {
                                StartedThreads.noteExit();
                            }
                            told.countDown();
                            rest.run();
                        },
                        "told");
        t.start();
        StartedThreads.keep(t);
        told.await();
        return t;
    }

    @Test
    void aThreadThatEndsAfterManyExitsIsAwaited() throws Exception {
        toldToEnd(() -> LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(200)));
        assertNull(StartedThreads.awaitEndBeforeNext());
    }

    @Test
    void aThreadThatWasTooLateIsAwaitedForAShortTime() {
        long next = Long.getLong(StartedThreads.NEXT_WAIT_PROPERTY, StartedThreads.DEFAULT_NEXT_WAIT_MILLIS);
        held();
        try {
            StartedThreads.setNextWaitMillis(1);
            String why = StartedThreads.awaitEndBeforeNext();
            assertTrue(why != null && why.contains("time limit of 1 ms"), why);
            StartedThreads.setNextWaitMillis(next);
            why = StartedThreads.awaitEndBeforeNext();
            assertTrue(why != null && why.endsWith("an earlier check has waited for it"), why);
            Thread releases =
                    new Thread(
                            () -> {
                                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
                                release.countDown();
                            });
            releases.start();
            assertNull(StartedThreads.awaitEndBeforeNext());
        } finally {
            StartedThreads.setNextWaitMillis(next);
        }
    }

    @Test
    void aThreadThatStillGoesOnIsNamed() throws Exception {
        AtomicBoolean end = new AtomicBoolean();
        Thread t =
                toldToEnd(
                        () -> {
                            while (!end.get()) {
                                StartedThreads.noteExit();
                            }
                        });
        try {
            String why = StartedThreads.awaitEndBeforeNext();
            assertTrue(why != null && why.endsWith("goes on after it was told 10000 times to end"), why);
        } finally {
            end.set(true);
            t.join();
        }
    }

    private static long millisSince(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    @Test
    void aThreadThatDoesNotEndIsReturnedWhenTheLimitIsReached() throws InterruptedException {
        Thread t = held();
        StartedThreads.setWaitMillis(200);
        long start = System.nanoTime();
        assertEquals(List.of(t), StartedThreads.awaitEnd());
        assertTrue(millisSince(start) >= 200);
        assertEquals(List.of(), StartedThreads.awaitEnd(), "it is forgotten");
    }

    /** The thread is released only when the check waits on after the interrupt, or has returned. */
    @Test
    void anInterruptDoesNotShortenTheWait() throws InterruptedException {
        Thread t = held();
        StartedThreads.setWaitMillis(30_000);
        Thread checker = Thread.currentThread();
        AtomicBoolean returned = new AtomicBoolean();
        checker.interrupt();
        Thread releaser =
                new Thread(
                        () -> {
                            while (!returned.get()) {
                                if (!checker.isInterrupted()
                                        && checker.getState() == Thread.State.TIMED_WAITING
                                        && inWait(checker)) {
                                    release.countDown();
                                    return;
                                }
                                Thread.onSpinWait();
                            }
                        });
        releaser.start();
        List<Thread> left;
        try {
            left = StartedThreads.awaitEnd();
        } finally {
            returned.set(true);
        }
        assertTrue(Thread.interrupted(), "the flag is set again");
        assertEquals(List.of(), left);
        assertTrue(!t.isAlive());
    }

    @Test
    void theEndOfAnIterationDoesNotWait() throws InterruptedException {
        Thread t = held();
        StartedThreads.setWaitMillis(30_000);
        long start = System.nanoTime();
        StartedThreads.dropEnded();
        assertTrue(millisSince(start) < 10_000);
        StartedThreads.setWaitMillis(0);
        assertEquals(List.of(t), StartedThreads.awaitEnd(), "a running thread is kept");
    }

    /**
     * The cleanup of a released process ends only when it sees the check in its wait, or the check
     * returned. So the test does not depend on the speed of the machine, with or without the wait.
     */
    @Test
    void theCheckIsInItsWaitWhileAProcessCleansUp() throws InterruptedException {
        StartedThreads.setWaitMillis(30_000);
        Thread checker = Thread.currentThread();
        AtomicBoolean returned = new AtomicBoolean();
        AtomicReference<String> seen = new AtomicReference<>();
        CountDownLatch cleaned = new CountDownLatch(1);
        Runnable body =
                () -> {
                    MpProcess.spawn(
                            "holder",
                            () -> {
                                try {
                                    Channel.recv(CommunicationModel.ASYN);
                                } finally {
                                    while (seen.get() == null) {
                                        if (returned.get()) {
                                            seen.set("the check had returned");
                                        } else if (inWait(checker)) {
                                            seen.set("the check waits");
                                        }
                                        Thread.onSpinWait();
                                    }
                                    cleaned.countDown();
                                }
                            });
                    MpProcess.spawn(
                                    "failer",
                                    () -> {
                                        throw new IllegalStateException("deliberate failure");
                                    })
                            .await();
                };
        assertThrows(JmcCheckerException.class, () -> check(body));
        returned.set(true);
        cleaned.await();
        assertEquals("the check waits", seen.get());
    }

    private static boolean inWait(Thread t) {
        for (StackTraceElement e : t.getStackTrace()) {
            if (e.getMethodName().equals("awaitEnd")) {
                return true;
            }
        }
        return false;
    }

    /** Threads are told apart by identity, and none of their own methods is called. */
    @Test
    void theMethodsOfAThreadOfTheProgramAreNotCalled() throws InterruptedException {
        /** A thread whose {@code equals} and {@code hashCode} fail. */
        class Own extends Thread {
            Own(Runnable r) {
                super(r);
            }

            @Override
            public int hashCode() {
                throw new IllegalStateException("hashCode of the program");
            }

            @Override
            public boolean equals(Object o) {
                throw new IllegalStateException("equals of the program");
            }
        }

        for (int i = 0; i < 2; i++) {
            Thread t = new Own(() -> await(release));
            t.start();
            StartedThreads.keep(t);
        }
        StartedThreads.setWaitMillis(0);
        assertEquals(2, StartedThreads.awaitEnd().size());
    }

    /** A tear-down of the strategy that throws does not skip the wait and is not hidden by it. */
    @Test
    void theWaitIsNotSkippedWhenTheStrategyFailsToTearDown() throws InterruptedException {
        StartedThreads.setWaitMillis(200);
        JmcRuntime.setup(
                new JmcRuntimeConfiguration.Builder()
                        .strategy(
                                new RandomSchedulingStrategy(1L, "build/test-results/started") {
                                    @Override
                                    public void teardown(JmcModelCheckerReport report) {
                                        throw new IllegalStateException("of the strategy");
                                    }
                                })
                        .build());
        held();
        IllegalStateException e =
                assertThrows(
                        IllegalStateException.class,
                        () -> JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/started")));
        assertEquals("of the strategy", e.getMessage());
        assertEquals(List.of(), StartedThreads.awaitEnd(), "the tear-down has taken the thread");
    }

    private static void check(Runnable body) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("mp-random")
                                .numIterations(1)
                                .seed(7L)
                                .reportPath("build/test-results/started")
                                .build())
                .check(new JmcFunctionalTestTarget("started", body::run));
    }

    /** The check keeps its verdict and returns although a process never ends its cleanup. */
    @Test
    void aCheckWhoseProcessNeverEndsReturnsWithItsVerdict() {
        StartedThreads.setWaitMillis(200);
        Runnable body =
                () -> {
                    MpProcess.spawn(
                            "holder",
                            () -> {
                                try {
                                    Channel.recv(CommunicationModel.ASYN);
                                } finally {
                                    StartedThreadsTest.await(release);
                                }
                            });
                    MpProcess.spawn(
                                    "failer",
                                    () -> {
                                        throw new IllegalStateException("deliberate failure");
                                    })
                            .await();
                };
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(body));
        assertTrue(e.getMessage().contains("deliberate failure"), e.getMessage());
    }
}
