package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Litmus tests of the strategy {@code jmt}: figures of Manson's thesis, 24 programs.
 *
 * <p>The programs and their expected verdicts are those of the litmus suite of jMT (Panneke and
 * Wehrheim), directory {@code jmanson-thesis}, written as Java methods: a location is a field, volatile if
 * the litmus test accesses it in volatile mode; a thread is a started and joined thread; a register
 * of the condition is an array element, read after the threads are joined. Each method asserts that the
 * outcome of the litmus test does not occur. For an allowed outcome the assertion failure is
 * expected; for a forbidden one the method also expects the number of executions the Java memory
 * model allows for the program (JLS §17.4.8), computed by an exhaustive search for justifications.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtLitmusMansonTest {

    /**
     * Litmus test {@code jmanson-thesis-fig-1-2}: the outcome is forbidden.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(4)
    public void jmansonThesisFig12() {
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
        assertFalse(out[0] == 42 && out[1] == 42);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-1-3}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig13() {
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
                    int r2 = r1 | 1;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    out[2] = r3;
                    m.x = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-2-1}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig21() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r2 = m.x;
                    out[0] = r2;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[1] = r1;
                    m.x = 2;
                });
        assertFalse(out[0] == 2 && out[1] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-2-2}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig22() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[0] = r2;
                },
                () -> {
                    m.x = 2;
                    int r1 = m.y;
                    out[1] = r1;
                });
        assertFalse(out[0] == 2 && out[1] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-2-5}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig25() {
        class M {
            int a;
            int b;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                    m.b = 1;
                },
                () -> {
                    int r1 = m.b;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                    int r3 = m.a;
                    out[2] = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 0 && out[2] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-3-1}: the outcome is forbidden.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(1)
    public void jmansonThesisFig31() {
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
                    if (r1 != 0) {
                        m.y = 42;
                    }
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    if (r2 != 0) {
                        m.x = 42;
                    }
                });
        assertFalse(out[0] != 0 || out[1] != 0);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-3-10}: the outcome is forbidden.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(8)
    public void jmansonThesisFig310() {
        class M {
            int x;
            int y;
            volatile int v;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[0] = r1;
                    m.v = 0;
                    int r2 = m.v;
                    m.y = 1;
                },
                () -> {
                    int r3 = m.y;
                    out[1] = r3;
                    m.v = 0;
                    int r4 = m.v;
                    m.x = 1;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-3-3a}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig33a() {
        class M {
            int a;
            int b;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                    if (r1 == r2) {
                        m.b = 2;
                    }
                },
                () -> {
                    int r3 = m.b;
                    out[2] = r3;
                    m.a = r3;
                });
        assertFalse(out[0] == 2 && out[1] == 2 && out[2] == 2);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-3-3b}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig33b() {
        class M {
            int a;
            int b;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    m.b = 2;
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = r1;
                    out[1] = r2;
                    if (true) {
                    }
                },
                () -> {
                    int r3 = m.b;
                    out[2] = r3;
                    m.a = r3;
                });
        assertFalse(out[0] == 2 && out[1] == 2 && out[2] == 2);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-3-5}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig35() {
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
                    } else {
                        m.x = 1;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-3-6}: the outcome is allowed.
     *
     * <p>Note in the source: repeat of CausalityTestCases-Test16
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig36() {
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
     * Litmus test {@code jmanson-thesis-fig-3-9}: the outcome is forbidden.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(180)
    public void jmansonThesisFig39() {
        class M {
            volatile int v1;
            volatile int v2;
        }

        M m = new M();
        int[] out = new int[4];
        JmtLitmus.run(
                () -> {
                    m.v1 = 1;
                },
                () -> {
                    m.v2 = 2;
                },
                () -> {
                    int r1 = m.v1;
                    out[0] = r1;
                    int r2 = m.v2;
                    out[2] = r2;
                },
                () -> {
                    int r3 = m.v2;
                    out[1] = r3;
                    int r4 = m.v1;
                    out[3] = r4;
                });
        assertFalse(out[0] == 1 && out[1] == 2 && out[2] == 0 && out[3] == 0);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-10}: the outcome is forbidden.
     *
     * <p>Note in the source: Ignored, because I suspect that Manson was wrong for 4.12,
     * and this example uses similar reasoning.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(3)
    public void jmansonThesisFig410() {
        class M {
            int a;
            int b;
            int c;
            int d;
        }

        M m = new M();
        int[] out = new int[4];
        JmtLitmus.run(
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    if (r1 == 0) {
                        m.b = 1;
                    }
                    int r2 = m.b;
                    out[1] = r2;
                    if (r2 == 1) {
                        m.c = 1;
                    }
                    int r3 = m.c;
                    out[2] = r3;
                    if (r3 == 1) {
                        m.d = 1;
                    }
                },
                () -> {
                    int r4 = m.d;
                    out[3] = r4;
                    if (r4 == 1) {
                        m.c = 1;
                        m.a = 1;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 0 && out[2] == 1 && out[3] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-11}: the outcome is forbidden.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(11)
    public void jmansonThesisFig411() {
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
                    if (r1 == 0) {
                        m.x = 1;
                    }
                },
                () -> {
                    int r2 = m.x;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    out[2] = r3;
                    m.x = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-12}: the outcome is forbidden.
     *
     * <p>Note in the source: Ignored, because the model actually forbids this.
     * In order to commit T0.2nd.Rx,
     * we must have it read from an hb-earlier committed Wx.
     * The only hb-earlier Wx1 is the conditional T0.Wx1.
     * But we must not commit this write,
     * because it is not part of any execution with T0.1st.Rx1.
     * The only other hb-earlier Wx is the initial Ix0.
     * But we cannot commit with value 1,
     * because we cannot create a committed Wx1 in time
     * that we can switch the rf edge to.
     * Creating such a committed Wx1 takes multiple steps,
     * starting with committing Wy1,
     * which we don't have,
     * because then we could not commit the read
     * because it is the source of that writes value.
     * Furthermore, except for the value (1 vs 42),
     * this is the same as Causality Test Case 18,
     * which is known to be forbidden despite intended allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(8)
    public void jmansonThesisFig412() {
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
                    if (r1 == 0) {
                        m.x = 1;
                    }
                    int r2 = m.x;
                    out[1] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    out[2] = r3;
                    m.x = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-5}: the outcome is forbidden.
     *
     * <p>Note in the source: repeat of CausalityTestCases-Test05 modulo renaming and different constant.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(12)
    public void jmansonThesisFig45() {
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
                    out[1] = r1;
                    m.y = r1;
                },
                () -> {
                    int r2 = m.y;
                    out[2] = r2;
                    m.x = r2;
                },
                () -> {
                    m.z = 42;
                },
                () -> {
                    int r0 = m.z;
                    out[0] = r0;
                    m.x = r0;
                });
        assertFalse(out[0] == 0 && out[1] == 42 && out[2] == 42);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-6}: the outcome is forbidden.
     *
     * <p>Note in the source: repeat of CausalityTestCases-Test10 modulo renaming and different constant.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(3)
    public void jmansonThesisFig46() {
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
                    out[1] = r1;
                    if (r1 == 1) {
                        m.y = 1;
                    }
                },
                () -> {
                    int r2 = m.y;
                    out[2] = r2;
                    if (r2 == 1) {
                        m.x = 1;
                    }
                },
                () -> {
                    m.z = 1;
                },
                () -> {
                    int r0 = m.z;
                    out[0] = r0;
                    if (r0 == 1) {
                        m.x = 42;
                    }
                });
        assertFalse(out[0] == 0 && out[1] == 42 && out[2] == 42);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-7}: the outcome is forbidden.
     *
     * <p>Note in the source: repeat of CausalityTestCases-Test18.
     * ignored, because the actual JMM disallows it.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(8)
    public void jmansonThesisFig47() {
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

    /**
     * Litmus test {@code jmanson-thesis-fig-4-8}: the outcome is forbidden.
     *
     * <p>Note in the source: repeat of CausalityTestCases-Test12, modulo replacing array by variables.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(4)
    public void jmansonThesisFig48() {
        class M {
            int x;
            int y;
            int a0 = 1;
            int a1 = 2;
        }

        M m = new M();
        int[] out = new int[4];
        JmtLitmus.run(
                () -> {
                    int r1 = m.x;
                    out[1] = r1;
                    if (r1 == 0) {
                        m.a0 = 0;
                    } else {
                        if (r1 == 1) {
                            m.a1 = 0;
                        } else {
                            int aoobe = 1;
                            out[0] = aoobe;
                        }
                    }
                    int r2 = m.a0;
                    out[2] = r2;
                    m.y = r2;
                },
                () -> {
                    int r3 = m.y;
                    out[3] = r3;
                    m.x = r3;
                });
        assertFalse(out[0] != 1 && out[1] == 1 && out[2] == 1 && out[3] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-4-9}: the outcome is forbidden.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(4)
    public void jmansonThesisFig49() {
        class M {
            int a;
            int b;
            int c;
            int d;
        }

        M m = new M();
        int[] out = new int[4];
        JmtLitmus.run(
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    if (r1 == 0) {
                        m.b = 1;
                    }
                },
                () -> {
                    int r2 = m.b;
                    out[1] = r2;
                    if (r2 == 1) {
                        m.c = 1;
                    }
                },
                () -> {
                    int r3 = m.c;
                    out[2] = r3;
                    if (r3 == 1) {
                        m.d = 1;
                    }
                },
                () -> {
                    int r4 = m.d;
                    out[3] = r4;
                    if (r4 == 1) {
                        m.c = 1;
                        m.a = 1;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 0 && out[2] == 1 && out[3] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-5-1}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig51() {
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
                    m.y = 1;
                },
                () -> {
                    int r2 = m.y;
                    out[1] = r2;
                    m.x = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-8-1}: the outcome is allowed.
     *
     * <p>Note in the source: Manson does not say whether this should be acceptable,
     * but he brings it up as an example of a relaxation allowed on TSO
     * and since he wants JMM to be efficiently implementable on TSO,
     * it is natural to also allow it in JMM.
     * He cites "Shared Memory Consistency Models: A Tutorial"
     * by Sarita V. Adve and Kourosh Gharachorloo,
     * but this work explicitly states in Figure 10.b
     * that this outcome is forbidden on SPARC TSO,
     * but allowed on the "processor consistency model" (PC).
     * The operational and herds axiomatic model of TSO prohibit this outcome.
     * His tool JavaSim produces a warning on this test
     * and says it is forbidden.
     * The JLS04 allows this.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig81() {
        class M {
            int a;
            int b;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    if (r1 == 1) {
                        m.b = 1;
                    }
                },
                () -> {
                    int r2 = m.b;
                    out[0] = r2;
                    if (r2 == 1) {
                        int r3 = m.a;
                        out[1] = r3;
                    }
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-8-2}: the outcome is allowed.
     *
     * <p>Note in the source: Manson is not very clear on whether this should be allowed,
     * but he states that another model not allowing this is a problem.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig82() {
        class M {
            int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                    int i = m.a;
                    out[0] = i;
                },
                () -> {
                    m.a = 2;
                    int j = m.a;
                    out[1] = j;
                });
        assertFalse(out[0] == 2 && out[1] == 1);
    }

    /**
     * Litmus test {@code jmanson-thesis-fig-8-3}: the outcome is allowed.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jmansonThesisFig83() {
        class M {
            int x;
            int y;
            int z;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    m.z = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.z;
                    out[1] = r2;
                    m.x = r2;
                },
                () -> {
                    int r3 = m.x;
                    out[2] = r3;
                    m.y = 1;
                });
        assertFalse(out[0] == 1 && out[1] == 1 && out[2] == 1);
    }
}
