package org.mpi_sws.jmc.integrations.junit5.descriptors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.mpi_sws.jmc.annotations.*;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.integrations.junit5.engine.JmcTestExecutor;
import org.mpi_sws.jmc.util.ExceptionUtil;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * A JUnit 5 test descriptor for a JMC method test.
 *
 * <p>This descriptor represents a single test method annotated with JMC annotations, allowing for
 * the execution of JMC checks as part of the test lifecycle.
 */
public class JmcMethodTestDescriptor extends AbstractTestDescriptor
        implements JmcExecutableTestDescriptor {

    /** Logger for per-test execution diagnostics. */
    private static final Logger LOGGER = LogManager.getLogger(JmcMethodTestDescriptor.class);

    /** The test method this descriptor runs through the model checker. */
    private final Method testMethod;
    /** The class of the test object: the declaring class of the method or a subclass of it. */
    private final Class<?> testClass;
    /** Whether the method is annotated with {@link JmcReplay} (replay a trace instead of exploring). */
    private final boolean isReplayTest;
    /** The enclosing class's {@link JmcCheckConfiguration} (from the parent), used as a fallback config. */
    private final JmcCheckConfiguration parentConfigAnnotation;

    /**
     * Builds a method descriptor for {@code testMethod} under its class descriptor.
     *
     * <p>Sets the unique id (parent's id + {@code ("method", methodName)}, with the parameter types
     * after the name if there are any, so that overloaded methods differ), the method name as the
     * display name, and a {@link MethodSource} that names the test class, also for an inherited method.
     * If a method nearer to the test class has the same name and parameters but does not override this
     * one, be it a test or not, the id and the display name begin with the declaring class (see {@link
     * JmcDescriptorUtil#isHidden}).
     *
     * <p>Records whether the method is a {@link JmcReplay} test and captures the parent's
     * class-level configuration for use as a fallback in {@link #execute()}.
     *
     * @param testMethod the test method to describe
     * @param parent the enclosing {@link JmcClassTestDescriptor}
     */
    public JmcMethodTestDescriptor(Method testMethod, JmcClassTestDescriptor parent) {
        super(
                parent.getUniqueId().append("method", idOf(testMethod, parent.getTestClass())),
                displayNameOf(testMethod, parent.getTestClass()),
                MethodSource.from(parent.getTestClass(), testMethod));
        this.testMethod = testMethod;
        this.testClass = parent.getTestClass();
        this.isReplayTest = testMethod.getAnnotation(JmcReplay.class) != null;
        this.parentConfigAnnotation = parent.getConfigAnnotation();
    }

    /**
     * The name of the method, followed by its parameter types if it has any, and after its declaring
     * class if it is hidden.
     */
    private static String idOf(Method method, Class<?> testClass) {
        String name = method.getName();
        if (JmcDescriptorUtil.isHidden(testClass, method)) {
            name = method.getDeclaringClass().getName() + "." + name;
        }
        if (method.getParameterCount() == 0) {
            return name;
        }
        return Arrays.stream(method.getParameterTypes())
                .map(Class::getName)
                .collect(Collectors.joining(", ", name + "(", ")"));
    }

    /** The name of the method, or its id if it is hidden, so that reports tell the two methods apart. */
    private static String displayNameOf(Method method, Class<?> testClass) {
        return JmcDescriptorUtil.isHidden(testClass, method)
                ? idOf(method, testClass)
                : method.getName();
    }

    /**
     * @return the test method
     */
    Method getTestMethod() {
        return testMethod;
    }

    /**
     * @return {@link Type#TEST} — this is a runnable leaf, not a container
     */
    @Override
    public Type getType() {
        return Type.TEST;
    }

    /**
     * Copies the fields of a {@link JmcCheckConfiguration} annotation into a checker-configuration
     * builder.
     *
     * <p>Transfers {@code numIterations}, {@code debug}, {@code seed}, {@code budget}, {@code timeout},
     * {@code maxEvents}, {@code reportPath}, {@code strategy}, {@code solver}, and {@code schedulingPolicy}. A {@code
     * seed} of {@code 0} is replaced with {@code System.nanoTime()} so each run gets a fresh seed.
     *
     * @param builder the configuration builder to populate
     * @param annotation the source {@link JmcCheckConfiguration} (from the method or the class)
     * @return the same builder, updated from the annotation
     */
    private JmcCheckerConfiguration.Builder buildFromAnnotation(
            JmcCheckerConfiguration.Builder builder, JmcCheckConfiguration annotation) {
        long seed = annotation.seed();
        int budget = annotation.budget();
        long timeout = annotation.timeout();
        if (annotation.seed() == 0L) {
            seed = System.nanoTime();
        }
        return builder.numIterations(annotation.numIterations())
                .debug(annotation.debug())
                .seed(seed)
                .budget(budget)
                .timeout(timeout)
                .maxEventsOf(annotation)
                .reportPath(annotation.reportPath())
                .strategyType(annotation.strategy())
                .solver(annotation.solver())
                .schedulingPolicy(annotation.schedulingPolicy())
                .bugDepth(annotation.bugDepth())
                .pctFairBound(annotation.pctFairBound());
    }

    /** Whether the configuration names a seed; without one each run has another. */
    private boolean namesSeed() {
        JmcCheckConfiguration ofMethod = testMethod.getAnnotation(JmcCheckConfiguration.class);
        JmcCheckConfiguration config = ofMethod != null ? ofMethod : parentConfigAnnotation;
        return config != null && config.seed() != 0L;
    }

    /**
     * The class whose strategy annotations hold if the method has none of its own.
     *
     * <p>This is the test class, but the declaring class of an inherited method if the test class has
     * no {@link JmcTrustStrategy} and the configuration names no strategy other than the default. So
     * a {@link JmcTrustStrategy} of the superclass is not silently replaced by the default strategy.
     * An explicit {@code "random"} cannot be told from the default.
     */
    private Class<?> strategyClass() {
        JmcCheckConfiguration ofMethod = testMethod.getAnnotation(JmcCheckConfiguration.class);
        JmcCheckConfiguration config = ofMethod != null ? ofMethod : parentConfigAnnotation;
        boolean namesStrategy = config != null && !config.strategy().equals("random");
        return namesStrategy || testClass.isAnnotationPresent(JmcTrustStrategy.class)
                ? testClass
                : testMethod.getDeclaringClass();
    }

    /**
     * Executes the JMC test method.
     *
     * <p>A static method or a method with parameters cannot run and fails here with a message that
     * says so.
     *
     * <p>This method creates an instance of the test class, configures the JMC checker based on
     * annotations, and executes the test method using the JMC Model Checker. For an inherited test
     * method the instance and the class-level configuration are those of the test class, not those of
     * the class that declares the method; for the strategy annotations see {@link #strategyClass}.
     *
     * <p>Configuration is resolved with precedence method ▷ class ▷ defaults: a method-level {@link
     * JmcCheckConfiguration} is used if present, otherwise the class-level one (via {@link
     * #parentConfigAnnotation}), otherwise built-in defaults (see {@link #buildFromAnnotation}). A
     * {@link JmcTimeout} annotation then overrides the timeout, and {@link
     * JmcDescriptorUtil#checkStrategyConfig} applies any strategy annotations.
     *
     * <p>Execution can be either running the model checker or replaying a previous execution and
     * depends on the annotation provided for the test method. If the method is annotated with
     * {@link JmcReplay}, it will replay the test method instead of executing it via {@link
     * JmcTestExecutor}. For a normal run, if the method is annotated with {@link JmcExpectExecutions}
     * the number of completed iterations ({@code totalIterations − blockedIterations}) is asserted to
     * match the expected value.
     *
     * <p>If the method is annotated with {@link JmcExpectAssertionFailure}, a {@link
     * JmcCheckerException} whose cause is an {@code AssertionError} is treated as success; a test
     * expected to fail that instead passes is turned into a {@link JmcCheckerException}.
     *
     * @throws JmcCheckerException If an error occurs during execution or configuration.
     */
    public void execute() throws JmcCheckerException {
        LOGGER.debug("JmcMethodTestDescriptor execute() called");
        if (Modifier.isStatic(testMethod.getModifiers())) {
            throw new JmcCheckerException(
                    "Test method " + testMethod + " cannot run: it is static.");
        }
        if (testMethod.getParameterCount() != 0) {
            throw new JmcCheckerException(
                    "Test method " + testMethod + " cannot run: it has parameters.");
        }
        // Only the constructor is resolved here. The instance itself is created by the target
        // inside every iteration (see JmcTestExecutor), so no iteration gets the object of a
        // previous one, and the constructor runs under the JMC runtime. Objects that a field
        // shares with the rest of the JVM are not reset by this.
        Constructor<?> testConstructor;
        try {
            if (Modifier.isAbstract(testClass.getModifiers())) {
                throw new InstantiationException(testClass.getName() + " is abstract");
            }
            testConstructor = testClass.getDeclaredConstructor();
            // Same access rule as the former eager newInstance(): an inaccessible constructor is
            // a configuration error reported here, not a failure inside an iteration.
            if (!testConstructor.canAccess(null)) {
                throw new IllegalAccessException(
                        "Constructor of " + testClass.getName() + " is not accessible");
            }
            // Initialize the test class here, before the run, as the former eager newInstance()
            // did. Otherwise its static initializer would run inside iteration 0, where an Error it
            // throws escapes the per-iteration target unwrapped. An initialization failure
            // propagates from here unchanged, as before.
            Class.forName(testClass.getName(), true, testClass.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new JmcCheckerException("Error creating instance of test class", e);
        } catch (NoSuchMethodException
                 | InstantiationException
                 | IllegalAccessException
                 | RuntimeException e) {
            LOGGER.error(
                    "Error creating instance of test class: {}",
                    testClass.getName(),
                    e);
            throw new JmcCheckerException("Error creating instance of test class", e);
        }
        JmcTestExecutor.InstanceSource instanceSource = testConstructor::newInstance;
        testMethod.setAccessible(true);

        // A test's report directory is the test framework's own, with or without a configuration annotation: cleaned
        // as before, and marked.
        JmcCheckerConfiguration.Builder configBuilder = new JmcCheckerConfiguration.Builder().wipeReportPath(true);
        if (testMethod.getAnnotation(JmcCheckConfiguration.class) != null) {
            // Method has JmcCheckConfiguration annotation use that
            JmcCheckConfiguration annotation =
                    testMethod.getAnnotation(JmcCheckConfiguration.class);
            LOGGER.debug("JmcCheckConfiguration annotation found");
            configBuilder = buildFromAnnotation(configBuilder, annotation);
        } else if (parentConfigAnnotation != null) {
            // Class has JmcCheckConfiguration annotation use that
            LOGGER.debug("JmcCheckConfiguration annotation found in class");
            configBuilder = buildFromAnnotation(configBuilder, parentConfigAnnotation);
        } else {
            LOGGER.debug("No JmcCheckConfiguration annotation found");
            // Use default values
        }
        if (testMethod.getAnnotation(JmcTimeout.class) != null) {
            JmcTimeout annotationTimeout = testMethod.getAnnotation(JmcTimeout.class);
            configBuilder =
                    configBuilder.timeout(
                            Duration.of(annotationTimeout.value(), annotationTimeout.unit()));
        }

        configBuilder =
                JmcDescriptorUtil.checkStrategyConfig(
                        configBuilder, strategyClass(), testMethod);

        boolean expectFailure = testMethod.getAnnotation(JmcExpectAssertionFailure.class) != null;
        boolean failed = false;
        try {
            JmcCheckerConfiguration config = configBuilder.build();
            if (isReplayTest) {
                if (!namesSeed() && !new JmcModelChecker(config).followsStoredSchedule()) {
                    throw new JmcCheckerException(
                            "@JmcReplay under this strategy runs the check again and needs its seed: set seed in"
                                    + " @JmcCheckConfiguration to the one the failed check has logged as \"Using seed\"");
                }
                JmcTestExecutor.executeReplayWithInstanceSource(testMethod, instanceSource, config);
            } else {
                JmcModelCheckerReport report =
                        JmcTestExecutor.executeWithInstanceSource(testMethod, instanceSource, config);
                if (testMethod.getAnnotation(JmcExpectExecutions.class) != null) {
                    JmcExpectExecutions expectExecutions =
                            testMethod.getAnnotation(JmcExpectExecutions.class);
                    int completeIteration = report.getTotalIterations() - report.getBlockedIterations();
                    if (completeIteration != expectExecutions.value()) {
                        throw new JmcCheckerException(
                                "Expected "
                                        + expectExecutions.value()
                                        + " executions, but got "
                                        + completeIteration);
                    }
                }
            }
        } catch (JmcCheckerException e) {
            if (expectFailure && ExceptionUtil.isAssertionError(e.getCause())) {
                failed = true;
            } else {
                LOGGER.error("Error executing test method: {}", testMethod.getName(), e);
                throw e;
            }
        }
        if (expectFailure && !failed) {
            throw new JmcCheckerException(
                    "Test method "
                            + testMethod.getName()
                            + " expected to fail but passed successfully.");
        }
    }
}
