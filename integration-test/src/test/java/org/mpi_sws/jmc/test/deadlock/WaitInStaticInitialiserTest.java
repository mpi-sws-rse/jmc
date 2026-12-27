package org.mpi_sws.jmc.test.deadlock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * While a class is initialised JMC runs no other thread; Java does. In a class of its own: once an
 * initialiser has failed, the class cannot be used again in the same JVM.
 */
@Timeout(300)
public class WaitInStaticInitialiserTest {

    @Test
    void aStaticInitialiserThatWaitsIsNoDeadlock() {
        DeadlockEndsExecutionTest.refused(
                "random",
                "a static initialiser that waits for another thread",
                () -> {
                    if (WaitsWhileInitialised.value == 1) {
                        throw new AssertionError("goes on");
                    }
                });
    }
}
