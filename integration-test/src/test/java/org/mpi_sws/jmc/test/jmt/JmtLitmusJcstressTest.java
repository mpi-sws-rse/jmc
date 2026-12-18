package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertFalse;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Litmus tests of the strategy {@code jmt}: samples of the jcstress suite, 27 programs.
 *
 * <p>The programs and their expected verdicts are those of the litmus suite of jMT (Panneke and
 * Wehrheim), directory {@code jcstress-java5}, written as Java methods: a location is a field, volatile if
 * the litmus test accesses it in volatile mode; a thread is a started and joined thread; a register
 * of the condition is an array element, read after the threads are joined. Each method asserts that the
 * outcome of the litmus test does not occur. For an allowed outcome the assertion failure is
 * expected; for a forbidden one the method also expects the number of executions the Java memory
 * model allows for the program (JLS §17.4.8), computed by an exhaustive search for justifications.
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtLitmusJcstressTest {

    /**
     * Litmus test {@code jcstress-UnobservedVolatileBarrierTest}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/tests-custom/src/main/java/org/openjdk/jcstress/tests/volatiles/UnobservedVolatileBarrierTest.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressUnobservedVolatileBarrierTest() {
        class M {
            int x;
            int y;
            volatile int v;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.v = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.v;
                    out[1] = r2;
                    int r3 = m.x;
                    out[2] = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 0 && out[2] == 0);
    }

    /**
     * Litmus test {@code jcstress-advanced-15-volatiles-are-not-fences}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/advanced/AdvancedJMM_15_VolatilesAreNotFences.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressAdvanced15VolatilesAreNotFences() {
        class M {
            int x;
            int y;
            volatile int b;
        }

        M m = new M();
        int[] out = new int[3];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.b = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.b;
                    out[1] = r2;
                    int r3 = m.x;
                    out[2] = r3;
                });
        assertFalse(out[0] == 1 && out[1] == 0 && out[2] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-plain_0_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadPlain00() {
        class M {
            int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-plain_0_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadPlain01() {
        class M {
            int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-plain_1_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadPlain10() {
        class M {
            int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-plain_1_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadPlain11() {
        class M {
            int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-volatile_0_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadVolatile00() {
        class M {
            volatile int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-volatile_0_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadVolatile01() {
        class M {
            volatile int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-volatile_1_0}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(3)
    public void jcstressBasics05CoherenceSameReadVolatile10() {
        class M {
            volatile int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-05-coherence-same-read-volatile_1_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_05_Coherence.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics05CoherenceSameReadVolatile11() {
        class M {
            volatile int a;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.a = 1;
                },
                () -> {
                    int r1 = m.a;
                    out[0] = r1;
                    int r2 = m.a;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-plain_0_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingPlain00() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-plain_0_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingPlain01() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-plain_1_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingPlain10() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-plain_1_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingPlain11() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-volatile_0_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingVolatile00() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-volatile_0_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingVolatile01() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-volatile_1_0}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(6)
    public void jcstressBasics06CausalityMessagePassingVolatile10() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-06-causality-message-passing-volatile_1_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_06_Causality.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics06CausalityMessagePassingVolatile11() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    m.y = 1;
                },
                () -> {
                    int r1 = m.y;
                    out[0] = r1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-plain_0_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerPlain00() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-plain_0_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerPlain01() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-plain_1_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerPlain10() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-plain_1_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerPlain11() {
        class M {
            int x;
            int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-volatile_0_0}: the outcome is forbidden.
     *
     * <p>Note in the source: forbidden per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectExecutions(6)
    public void jcstressBasics07ConsensusDekkerVolatile00() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-volatile_0_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerVolatile01() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-volatile_1_0}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerVolatile10() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 0);
    }

    /**
     * Litmus test {@code jcstress-basics-07-consensus-dekker-volatile_1_1}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/jmm/basic/BasicJMM_07_Consensus.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressBasics07ConsensusDekkerVolatile11() {
        class M {
            volatile int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int r1 = m.y;
                    out[0] = r1;
                },
                () -> {
                    m.y = 1;
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 1 && out[1] == 1);
    }

    /**
     * Litmus test {@code jcstress-rmw-09-gas-effects-1-cts-cts}: the outcome is allowed.
     *
     * <p>Note in the source: allowed per https://github.com/openjdk/jcstress/blob/1d143cbd430f4cca63a8f0c8c1fad3aabc065421/jcstress-samples/src/main/java/org/openjdk/jcstress/samples/primitives/rmw/RMW_09_GAS_Effects.java
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 100000)
    @JmcExpectAssertionFailure
    public void jcstressRmw09GasEffects1CtsCts() {
        class M {
            int x;
            volatile int y;
        }

        M m = new M();
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    m.x = 1;
                    int t = m.y;
                    if (t == 1) {
                        m.y = 0;
                    }
                    int r1 = t;
                    out[0] = r1;
                },
                () -> {
                    int t = m.y;
                    if (t == 0) {
                        m.y = 1;
                    }
                    int r2 = m.x;
                    out[1] = r2;
                });
        assertFalse(out[0] == 0 && out[1] == 0);
    }
}
