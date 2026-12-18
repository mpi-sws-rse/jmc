package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Litmus tests of the strategy {@code jmt}: programs of Ševčík and Aspinall, 6 programs.
 *
 * <p>The programs and their expected verdicts are those of the litmus suite of jMT (Panneke and
 * Wehrheim), directory {@code sevcik}, written as Java methods: a location is a field, volatile if
 * the litmus test accesses it in volatile mode; a thread is a started and joined thread; a register
 * of the condition is an array element, read after the threads are joined. Each method asserts that the
 * outcome of the litmus test does not occur. For an allowed outcome the assertion failure is
 * expected; for a forbidden one the method also expects the number of executions the Java memory
 * model allows for the program (JLS §17.4.8), computed by an exhaustive search for justifications.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtLitmusSevcikTest {

    /**
     * Litmus test {@code SA08-irrelevant-read-introduction-source}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per SA08 Section 4.1
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(5)
    public void sa08IrrelevantReadIntroductionSource() {
        class M {
            int x;
            int y;
            int z;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.z;
                    out[0] = r1;
                    if (r1 == 0) {
                        int r3 = m.x;
                        if (r3 == 1) {
                            m.y = 1;
                        }
                    } else {
                        int r5 = 1;
                        m.y = r1;
                    }
                },
                () -> {
                    m.x = 1;
                    int r2 = m.y;
                    out[1] = r2;
                    m.z = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code SA08-irrelevant-read-introduction-target}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per SA08 Section 4.1
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void sa08IrrelevantReadIntroductionTarget() {
        class M {
            int x;
            int y;
            int z;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.z;
                    out[0] = r1;
                    if (r1 == 0) {
                        int r3 = m.x;
                        if (r3 == 1) {
                            m.y = 1;
                        }
                    } else {
                        int r4 = m.x;
                        int r5 = 1;
                        m.y = r1;
                    }
                },
                () -> {
                    m.x = 1;
                    int r2 = m.y;
                    out[1] = r2;
                    m.z = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code SA08-redundant-read-after-read-elimination-source}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per SA08 Section 4.1
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(3)
    public void sa08RedundantReadAfterReadEliminationSource() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[0] = r2;
                    if (r2 == 1) {
                        int r3 = m.y;
                        m.x = r3;
                    } else {
                        m.x = 1;
                    }
                });
        assertFalse(out[0] == 1);
    }

    /**
     * Litmus test {@code SA08-redundant-read-after-read-elimination-target}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per SA08 Section 4.1
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void sa08RedundantReadAfterReadEliminationTarget() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[0] = r2;
                    if (r2 == 1) {
                        int r3 = r2;
                        m.x = r3;
                    } else {
                        m.x = 1;
                    }
                });
        assertFalse(out[0] == 1);
    }

    /**
     * Litmus test {@code Sevcik-2008-Tester-source}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per S08 Figure 1
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(3)
    public void sevcik2008TesterSource() {
        class M {
            int x;
            int y;
            volatile int z;
        }

        M m = new M();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    m.y = r1;
                    int ans = r1;
                },
                () -> {
                    int r1 = m.z;
                    int r2 = m.y;
                    if (r2 == 1) {
                        int r3 = m.y;
                        m.x = r3;
                    } else {
                        m.x = 1;
                    }
                    int ans = r2;
                    out[0] = ans;
                });
        assertFalse(out[0] == 1);
    }

    /**
     * Litmus test {@code Sevcik-2008-Tester-target}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per S08 Section 2
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void sevcik2008TesterTarget() {
        class M {
            int x;
            int y;
            volatile int z;
        }

        M m = new M();
        int[] out = new int[1];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    m.y = r1;
                    int ans = r1;
                },
                () -> {
                    int r1 = m.z;
                    int r2 = m.y;
                    m.x = 1;
                    int ans = r2;
                    out[0] = ans;
                });
        assertFalse(out[0] == 1);
    }
}
