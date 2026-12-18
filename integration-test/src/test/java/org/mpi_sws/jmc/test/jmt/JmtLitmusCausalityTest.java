package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Litmus tests of the strategy {@code jmt}: the causality test cases of Pugh et al., 15 programs.
 *
 * <p>The programs and their expected verdicts are those of the litmus suite of jMT (Panneke and
 * Wehrheim), directory {@code causality-test-cases}, written as Java methods: a location is a field, volatile if
 * the litmus test accesses it in volatile mode; a thread is a started and joined thread; a register
 * of the condition is an array element, read after the threads are joined. Each method asserts that the
 * outcome of the litmus test does not occur. For an allowed outcome the assertion failure is
 * expected; for a forbidden one the method also expects the number of executions the Java memory
 * model allows for the program (JLS §17.4.8), computed by an exhaustive search for justifications.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtLitmusCausalityTest {

    /**
     * Litmus test {@code causality-test-case-01}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase01() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    if (r1 >= 0) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    m.x = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-02}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase02() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                    if (r1 == r2) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r3 = m.y;
                    out[2] = r3;
                    m.x = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-03}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase03() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                    if (r1 == r2) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r3 = m.y;
                    out[2] = r3;
                    m.x = r3;
                },
                () -> {
                    m.x = 2;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-04}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(4)
    public void causalityTestCase04() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    m.x = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-05}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(12)
    public void causalityTestCase05() {
        class M {
            int x;
            int y;
            int z;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    m.x = r2;
                },
                () -> {
                    m.z = 1;
                },
                () -> {
                    int r3 = m.z;
                    out[2] = r3;
                    m.x = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 0);
    }

    /**
     * Litmus test {@code causality-test-case-06}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase06() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    if (r1 == 1) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    if (r2 == 1) {
                        m.x = 1;
                    }
                    if (r2 == 0) {
                        m.x = 1;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-07}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase07() {
        class M {
            int x;
            int y;
            int z;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r1 = m.z;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    out[2] = r3;
                    m.z = r3;
                    m.x = 1;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-08}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase08() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    int r2 = 1 + r1 * r1 - r1;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    m.x = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-09}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase09() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    int r2 = 1 + r1 * r1 - r1;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    m.x = r3;
                },
                () -> {
                    m.x = 2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-10}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(4)
    public void causalityTestCase10() {
        class M {
            int x;
            int y;
            int z;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    if (r1 == 1) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    if (r2 == 1) {
                        m.x = 1;
                    }
                },
                () -> {
                    m.z = 1;
                },
                () -> {
                    int r3 = m.z;
                    out[2] = r3;
                    if (r3 == 1) {
                        m.x = 1;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 0);
    }

    /**
     * Litmus test {@code causality-test-case-11}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase11() {
        class M {
            int x;
            int y;
            int z;
            int w;
        }

        M m = new M();
        int[] out = new int[4];
        JmtLitmus.run(
                () -> {
                    int r1 = m.z;
                    out[0] = r1;
                    m.w = r1;
                    int r2 = m.x;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r4 = m.w;
                    out[3] = r4;
                    int r3 = m.y;
                    out[2] = r3;
                    m.z = r3;
                    m.x = 1;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1 && out[3] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-13}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(1)
    public void causalityTestCase13() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    if (r1 == 1) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    if (r2 == 1) {
                        m.x = 1;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-16}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void causalityTestCase16() {
        class M {
            int x;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    m.x = 1;
                },
                () -> {
                    int r2 = m.x;
                    out[1] = r2;
                    m.x = 2;
                });
        assertFalse(out[0] == 2 && out[1] == 1);
    }

    /**
     * Litmus test {@code causality-test-case-17}: the outcome is forbidden.
     *
     * <p>Note in the source: intended allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     * actually disallowed per Aspinall and Sevcik "Formalising Java’s Data Race Free Guarantee" Section 4
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(8)
    public void causalityTestCase17() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r3 = m.x;
                    out[2] = r3;
                    if (r3 != 42) {
                        m.x = 42;
                    }
                    int r1 = m.x;
                    out[0] = r1;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    m.x = r2;
                });
        assertFalse(out[0] == 42 && out[1] == 42 && out[2] == 42);
    }

    /**
     * Litmus test {@code causality-test-case-18}: the outcome is forbidden.
     *
     * <p>Note in the source: intended allowed per http://www.cs.umd.edu/~pugh/java/memoryModel/CausalityTestCases.html
     * actually disallowed per Aspinall and Sevcik "Formalising Java’s Data Race Free Guarantee" Section 4
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(8)
    public void causalityTestCase18() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r3 = m.x;
                    out[2] = r3;
                    if (r3 == 0) {
                        m.x = 42;
                    }
                    int r1 = m.x;
                    out[0] = r1;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    m.x = r2;
                });
        assertFalse(out[0] == 42 && out[1] == 42 && out[2] == 42);
    }
}
