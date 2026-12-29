package org.mpi_sws.jmc.annotations;

import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Duration;

/**
 * Marks and configures a JMC test.
 *
 * <p>Like {@link JmcCheck} it is a discovery marker, and additionally it is the <em>parameter
 * source</em> for a run: its elements (strategy, iterations, seed, timeout, ...) are copied into a
 * {@code JmcCheckerConfiguration} by the JUnit descriptors ({@code
 * JmcMethodTestDescriptor.buildFromAnnotation}, and equivalently {@code
 * JmcCheckerConfiguration.fromAnnotation}). It applies to a method or a type; a method-level
 * annotation takes precedence over a class-level one. Retained at runtime for reflective reading. A
 * test needs this (or {@link JmcCheck}) to be discovered, and a stopping condition — either {@link
 * #numIterations()} or a {@link JmcTimeout}.
 *
 * <p>On a class, it makes a test of every method that is not private, not static, has no parameters
 * and returns {@code void}, and is their configuration. This includes public helper methods, such as
 * {@code public void reset()}, and in Scala {@code def reset(): Unit} and the accessor of a {@code val
 * x: Unit}. The accessors of other fields are not tests, because they return a value or have a
 * parameter. Inherited methods count too. To choose the tests one by one, annotate the methods and not
 * the class.
 *
 * <p>An inherited test runs on an object of the class that is run as the test, not of the class that
 * declares the method. As for every test, that class must be public and not abstract, and must have a
 * public constructor without parameters.
 *
 * <p>A {@code @JmcTrustStrategy} is taken from the method, else from the class that is run as the test,
 * else, for an inherited method, from the class that declares it, unless the configuration names a
 * {@link #strategy()} other than the default {@code "random"}.
 *
 * <p>A method with its own {@link JmcCheck} or {@code JmcCheckConfiguration} is always taken as a test.
 * If the class has the annotation, so is a method with any other JMC annotation for tests, such as
 * {@link JmcTimeout} or {@link JmcExpectExecutions}. If such a method cannot run, because it is static
 * or has parameters, the test fails with a message that says so. A class with the annotation and
 * without any test method is reported as a failed test.
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface JmcCheckConfiguration {
    /**
     * The strategy to use for the JMC check.
     *
     * <p>Available strategies include:
     *
     * <ul>
     *   <li><code>random</code> - Randomly explores the state space.
     *   <li><code>pct</code> - Probabilistic Concurrency Testing: a priority-based randomized
     *       scheduler with a probabilistic guarantee of finding bugs of a given {@link #bugDepth()}.
     *   <li><code>fair-pct</code> - PCT followed by a fair (uniform-random) execution suffix; see
     *       {@link #pctFairBound()}.
     *   <li><code>trust</code> - Uses Trust to exhaustively enumerate all executions.
     * </ul>
     *
     * @return the strategy name
     */
    String strategy() default "random";

    /**
     * The symbolic solver to use.
     *
     * @return the solver selection ({@code "off"} disables symbolic execution)
     */
    String solver() default "off";

    /**
     * The scheduling policy for the {@code trust} strategy family.
     *
     * @return the scheduling policy ({@code RANDOM} or {@code FIFO})
     */
    TrustStrategy.SchedulingPolicy schedulingPolicy() default TrustStrategy.SchedulingPolicy.RANDOM;

    /**
     * The number of iterations to run for the JMC check.
     *
     * <p>Either this parameter or a {@link JmcTimeout} annotation should be specified for each test
     *
     * @return the number of iterations
     */
    int numIterations() default 100;

    /**
     * Enables debug logs and additional information based on the strategy used.
     *
     * @return true if debug mode is enabled, false otherwise
     */
    boolean debug() default false;

    /**
     * The path where the JMC report will be generated.
     *
     * <p>By default, the report is generated in "build/test-results/jmc-report".
     *
     * @return the report path
     */
    String reportPath() default "build/test-results/jmc-report";

    /**
     * The seed for the random number generator used in the JMC check.
     *
     * <p>By default, the seed is set to 0, which means a new random seed will be created at
     * runtime.
     *
     * @return the seed value
     */
    long seed() default 0;

    /**
     * The budget for the estimation strategy.
     *
     * @return the budget
     */
    int budget() default 2;

    /**
     * The target bug depth {@code d} for the PCT strategies (<code>pct</code>, <code>fair-pct</code>).
     *
     * <p>PCT installs {@code d - 1} priority change points and finds a bug of depth {@code d} with
     * probability at least {@code 1 / (n * k^(d-1))} per iteration. Must be at least 1; the default
     * (3) targets bugs of depth up to 3. Ignored by non-PCT strategies.
     *
     * @return the target bug depth
     */
    int bugDepth() default 3;

    /**
     * The fair-suffix bound for the <code>fair-pct</code> strategy: the number of priority-controlled
     * scheduling decisions before switching to a uniform-random ("fair") suffix.
     *
     * <p>A value {@code <= 0} (the default) selects automatic mode, in which the bound for each
     * iteration is the largest number of decisions seen in any previous run — so normal-length runs
     * stay entirely under PCT and only an abnormally long run (a spin-loop livelock) switches to the
     * fair suffix. Ignored by strategies other than <code>fair-pct</code>.
     *
     * @return the fair-suffix bound, or a non-positive value for automatic mode
     */
    int pctFairBound() default 0;

    /**
     * The wall-clock timeout for the run, in milliseconds.
     *
     * <p>A value of {@code -1} (the default) means no timeout. For a unit-aware timeout prefer the
     * {@link JmcTimeout} annotation, which overrides this value.
     *
     * @return the timeout in milliseconds, or {@code -1} for none
     */
    long timeout() default -1L;

    /**
     * The largest number of events of one execution; 0 for no bound, {@code -1} for the default, which
     * is the system property {@code jmc.maxEvents} or else 100000.
     *
     * <p>A thread that never ends makes an execution that never ends, and the timeout is looked at
     * only between executions. If an execution has more events, the check fails as incomplete, and
     * the message names the thread with the most events.
     *
     * <p>Limits:
     *
     * <ul>
     *   <li>A thread that loops without an event (no shared access, no call that JMC replaces) is not
     *       noticed, and the check does not end.
     *   <li>Under trust, a thread that only notifies in a loop gives no other thread a turn. Without a
     *       bound the check does not end, and with one the failure of another thread after that is not
     *       found.
     *   <li>The execution is ended by an exception, and then by an error, in the main thread. If the
     *       program catches every {@link Throwable} in a loop there, the check does not end.
     *   <li>The estimators and the replay of a message-passing graph can stop all threads of an
     *       execution. The events of a thread that is being stopped are not counted, so a {@code
     *       finally} block that never ends still keeps the check from ending.
     *   <li>If a thread other than main fails before the bound is passed, the check reports that
     *       failure and not the bound (an exception, other than an error, of a task of a pool
     *       or of a future goes into its future and is no such failure; a stage of a {@code
     *       CompletableFuture} keeps an error in its future as well); what a thread throws
     *       after the execution was ended for the bound is not reported. A strategy that takes
     *       a failed assertion over to report it later (jmt) does not get to report it when
     *       the bound ends the checking: the bound is reported then. The check fails in either
     *       case.
     * </ul>
     *
     * @return the bound
     */
    long maxEvents() default -1L;
}
