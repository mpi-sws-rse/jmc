package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingConsumer;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/**
 * A check ends when the program uses a lock whose {@code hashCode()} reads a shared field. The read
 * gives up control, so it must not happen while the strategy handles the lock's event.
 */
@JmcIgnoreInstrumentation
public class OwnHashCodeLockTest {

    private static void check(ThrowingConsumer<OwnHashCodeLockProgram> body) {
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
                                    "OwnHashCodeLockProgram",
                                    () -> {
                                        try {
                                            body.accept(new OwnHashCodeLockProgram());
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
        check(OwnHashCodeLockProgram::oneThread);
    }

    @Test
    public void twoThreads() {
        check(OwnHashCodeLockProgram::twoThreads);
    }

    @Test
    public void equalLocksNested() {
        check(OwnHashCodeLockProgram::equalLocksNested);
    }
}
