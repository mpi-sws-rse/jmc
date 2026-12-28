package org.mpi_sws.jmc.test.statics;

import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The first use of a class through a handle of {@code java.lang.invoke}. JMC adds no call before
 * the use of a handle, a limit that {@link org.mpi_sws.jmc.runtime.StaticInit} names. The tests
 * assert what a program finds because of it, which is not what Java gives; if one fails, the limit
 * has changed.
 *
 * <p>The tests are skipped if the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class HandleLimitsTest {

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    /**
     * The read by a handle is the only use of the class, whose initialiser so never runs: the
     * program finds 0. Java gives 5.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void limitReadOnlyByHandle(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 0, HandlePrograms::readsOnlyByHandle);
    }

    /**
     * The read by a handle is the first use of the class, and a direct write follows. The expected
     * value is that of Java.
     */
    @Disabled(
            "Limit: finds what the last execution in the JVM left, so the value depends on the"
                    + " checks that ran before")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void limitReadByHandleBeforeAWrite(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 5, HandlePrograms::readsByHandleAndWrites);
    }

    /**
     * The write by a handle is the first use of the class. The direct read that follows stores the
     * initial value before it reads, so the write is lost: the program finds 5. Java gives 9.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void limitWriteByHandleBeforeARead(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 5, HandlePrograms::writesByHandle);
    }
}
