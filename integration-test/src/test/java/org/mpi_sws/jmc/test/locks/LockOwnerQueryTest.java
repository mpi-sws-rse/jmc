package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/** {@code ReentrantLock.isHeldByCurrentThread()} gives the right answer under the random strategy. */
@JmcIgnoreInstrumentation
public class LockOwnerQueryTest {

    private static void check(ThrowingConsumer<LockOwnerQueryProgram> body) {
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            JmcCheckerConfiguration config =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType("random")
                            .numIterations(20)
                            .seed(1L)
                            .build();
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    "LockOwnerQueryProgram",
                                    () -> {
                                        try {
                                            body.accept(new LockOwnerQueryProgram());
                                        } catch (RuntimeException | Error e) {
                                            throw e;
                                        } catch (Throwable e) {
                                            throw new IllegalStateException(e);
                                        }
                                    }));
        });
    }

    @Test
    public void oneThread() {
        check(LockOwnerQueryProgram::oneThread);
    }

    @Test
    public void twoLocks() {
        check(LockOwnerQueryProgram::twoLocks);
    }

    @Test
    public void afterTryLock() {
        check(LockOwnerQueryProgram::afterTryLock);
    }

    @Test
    public void heldByAnotherThread() {
        check(LockOwnerQueryProgram::heldByAnotherThread);
    }

    @Test
    public void twoThreadsLockAndAsk() {
        check(LockOwnerQueryProgram::twoThreadsLockAndAsk);
    }
}
