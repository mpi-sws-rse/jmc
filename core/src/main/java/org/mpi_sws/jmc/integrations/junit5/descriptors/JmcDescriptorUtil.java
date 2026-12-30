package org.mpi_sws.jmc.integrations.junit5.descriptors;

import org.junit.platform.commons.annotation.Testable;
import org.junit.platform.commons.support.AnnotationSupport;
import org.junit.platform.commons.util.ReflectionUtils;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.JmcReplay;
import org.mpi_sws.jmc.annotations.JmcTimeout;
import org.mpi_sws.jmc.annotations.strategies.JmcEstimationStrategy;
import org.mpi_sws.jmc.annotations.strategies.JmcMeasureGraphCoverage;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.exceptions.JmcInvalidConfigurationException;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Duration;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Utility class for handling JMC descriptor configurations and for finding test methods.
 *
 * <p>This class provides methods to check and update JMC checker configurations based on
 * annotations present on classes or methods, and decides which methods are tests.
 */
public class JmcDescriptorUtil {

    /**
     * The other annotations that are meant for a test method. They make a method a test only if its
     * class has {@link JmcCheckConfiguration}.
     */
    private static final List<Class<? extends Annotation>> OTHER_TEST_ANNOTATIONS =
            List.of(
                    JmcExpectAssertionFailure.class,
                    JmcExpectExecutions.class,
                    JmcReplay.class,
                    JmcTimeout.class,
                    JmcTrustStrategy.class,
                    JmcEstimationStrategy.class,
                    JmcMeasureGraphCoverage.class);

    /**
     * Decides whether a method is a JMC test of a class.
     *
     * <p>A method with its own {@link JmcCheck} or {@link JmcCheckConfiguration} always is, also if
     * it cannot run: {@link JmcMethodTestDescriptor#execute()} then reports why. If the class has
     * {@link JmcCheckConfiguration}, the same holds for a method with any other JMC annotation for
     * tests, such as {@link JmcExpectExecutions}, and every other method that can be a test is one
     * too: it is not private and not static, has no parameters and returns {@code void}. Synthetic
     * methods, which include bridge methods, are never tests; the compiler copies annotations to
     * bridge methods.
     *
     * @param testClass the class that is searched for tests; the method can be an inherited one
     * @param method    the method
     * @return {@code true} if the method is a test
     */
    public static boolean isTestMethod(Class<?> testClass, Method method) {
        if (method.isSynthetic()) {
            return false;
        }
        if (isMarked(method)) {
            return true;
        }
        if (!testClass.isAnnotationPresent(JmcCheckConfiguration.class)) {
            return false;
        }
        if (hasOtherTestAnnotation(method)) {
            return true;
        }
        return !Modifier.isPrivate(method.getModifiers())
                && !Modifier.isStatic(method.getModifiers())
                && method.getParameterCount() == 0
                && method.getReturnType() == void.class;
    }

    /**
     * @param method the method to inspect
     * @return {@code true} if the method carries any JMC annotation that is meant for a test method
     */
    public static boolean hasTestAnnotation(Method method) {
        return isMarked(method) || hasOtherTestAnnotation(method);
    }

    /**
     * Whether a method without a JMC annotation has an annotation of another engine for tests: one that
     * is marked as {@link Testable}, as those of JUnit Jupiter are, or {@code @Test} of JUnit 4.
     *
     * @param method a method for which {@link #hasTestAnnotation} does not hold
     * @return {@code true} if the method is meant for another engine
     */
    public static boolean isTestOfAnotherEngine(Method method) {
        return AnnotationSupport.isAnnotated(method, Testable.class)
                || Arrays.stream(method.getAnnotations())
                        .anyMatch(a -> a.annotationType().getName().equals("org.junit.Test"));
    }

    /** Whether the method carries one of the two annotations that make a test in every class. */
    private static boolean isMarked(Method method) {
        return method.isAnnotationPresent(JmcCheckConfiguration.class)
                || method.isAnnotationPresent(JmcCheck.class);
    }

    /** Whether the method carries one of the {@link #OTHER_TEST_ANNOTATIONS}. */
    private static boolean hasOtherTestAnnotation(Method method) {
        return OTHER_TEST_ANNOTATIONS.stream().anyMatch(method::isAnnotationPresent);
    }

    /**
     * Finds the JMC tests of a class, the inherited ones first.
     *
     * <p>Several tests can have the same name and parameters: a private method of a superclass, or a
     * package-private one of another package, is not overridden by a method of the class. Each of them
     * runs. A default method of an interface that another method of the class replaces is left out,
     * because a call of it runs the other one, also if that is no test (see {@link
     * #findReplacedTests}).
     *
     * @param testClass the class that is searched for tests
     * @return the methods that {@link #isTestMethod} accepts
     */
    public static List<Method> findTestMethods(Class<?> testClass) {
        return withoutReplaced(findAllMethods(testClass)).stream()
                .filter(method -> isTestMethod(testClass, method))
                .toList();
    }

    /**
     * Finds the default methods of interfaces that would be tests of a class, but are replaced by a
     * method of a superclass or of another interface that is no test. Neither of the two is run.
     *
     * @param testClass the class that is searched for tests
     * @return the replaced methods
     */
    public static List<Method> findReplacedTests(Class<?> testClass) {
        List<Method> all = findAllMethods(testClass);
        List<Method> replacing =
                withoutReplaced(all).stream()
                        .filter(method -> !isTestMethod(testClass, method))
                        .toList();
        return all.stream()
                .filter(method -> isTestMethod(testClass, method))
                .filter(method -> replacing.stream().anyMatch(other -> replaces(other, method)))
                .toList();
    }

    /** All methods of the class, tests or not, the inherited ones first. */
    private static List<Method> findAllMethods(Class<?> testClass) {
        return ReflectionUtils.findMethods(
                testClass, method -> true, ReflectionUtils.HierarchyTraversalMode.TOP_DOWN);
    }

    /** The methods without the default methods that another one of them replaces. */
    private static List<Method> withoutReplaced(List<Method> methods) {
        return methods.stream()
                .filter(method -> methods.stream().noneMatch(other -> replaces(other, method)))
                .toList();
    }

    /**
     * Finds the test that a selected method stands for, which is a test that the search of the class
     * finds.
     *
     * <p>It is the method itself, or the test with the same name and parameters if the selected method
     * is synthetic or overridden. Selection by name gives a synthetic bridge method for a public method
     * that is inherited from a superclass that is not public.
     *
     * @param testClass the selected class
     * @param selected  the selected method
     * @return the test method, or empty if the selected method is no test
     */
    public static Optional<Method> findTestMethod(Class<?> testClass, Method selected) {
        List<Method> tests = findTestMethods(testClass);
        if (tests.contains(selected)) {
            return Optional.of(selected);
        }
        if (!selected.isSynthetic() && !isTestMethod(testClass, selected)) {
            return Optional.empty();
        }
        return tests.stream()
                .filter(test -> haveSameSignature(test, selected))
                .reduce((first, second) -> second);
    }

    /**
     * Whether a test of the class has the same name and parameters as another method that is nearer to
     * the class, be it a test or not. The plain name stands for the nearest one; the others need their
     * declaring class to be told apart. A method of a superclass is nearer than one of an interface,
     * and a method of an interface that is no test hides nothing. A private method of a superclass
     * that is no test does not hide a method of an interface, because a call of the latter is not
     * replaced by it.
     *
     * @param testClass the class that is searched for tests
     * @param method    a test method of the class
     * @return {@code true} if the name and the parameters do not identify the method
     */
    static boolean isHidden(Class<?> testClass, Method method) {
        if (method.getDeclaringClass() == testClass) {
            return false;
        }
        return withoutReplaced(findAllMethods(testClass)).stream()
                .filter(other -> haveSameSignature(other, method))
                .filter(
                        other ->
                                isTestMethod(testClass, other)
                                        || !other.getDeclaringClass().isInterface()
                                                && (!method.getDeclaringClass().isInterface()
                                                        || !Modifier.isPrivate(other.getModifiers())))
                .sorted(Comparator.comparing(other -> !other.getDeclaringClass().isInterface()))
                .reduce((first, second) -> second)
                .filter(nearest -> !nearest.equals(method))
                .isPresent();
    }

    /** Whether a call of {@code method}, a default method of an interface, runs {@code other}. */
    private static boolean replaces(Method other, Method method) {
        Class<?> declaring = method.getDeclaringClass();
        Class<?> otherDeclaring = other.getDeclaringClass();
        return declaring.isInterface()
                && !Modifier.isStatic(method.getModifiers())
                && Modifier.isPublic(other.getModifiers())
                && !Modifier.isStatic(other.getModifiers())
                && haveSameSignature(other, method)
                && (!otherDeclaring.isInterface()
                        || declaring != otherDeclaring
                                && declaring.isAssignableFrom(otherDeclaring));
    }

    /** Whether two methods have the same name and the same parameter types. */
    static boolean haveSameSignature(Method first, Method second) {
        return first.getName().equals(second.getName())
                && Arrays.equals(first.getParameterTypes(), second.getParameterTypes());
    }

    /**
     * Checks the provided class and method for JMC trust strategy annotations and updates the JMC
     * checker configuration builder accordingly.
     *
     * @param builder The JMC checker configuration builder to update.
     * @param clazz   The class to check for annotations.
     * @param method  The method to check for annotations.
     * @return An updated JMC checker configuration builder.
     */
    public static JmcCheckerConfiguration.Builder checkStrategyConfig(
            JmcCheckerConfiguration.Builder builder, Class<?> clazz, Method method)
            throws JmcInvalidConfigurationException {
        if (method != null && hasStrategyAnnotation(method)) {
            return updateBuilderFromAnnotation(builder, method);
        } else if (clazz != null && hasStrategyAnnotation(clazz)) {
            return updateBuilderFromAnnotation(builder, clazz);
        } else {
            return builder;
        }
    }

    /**
     * @param method the method to inspect
     * @return {@code true} if the method carries {@link JmcTrustStrategy}
     */
    private static boolean hasStrategyAnnotation(Method method) {
        return method.isAnnotationPresent(JmcTrustStrategy.class);
    }

    /**
     * @param clazz the class to inspect
     * @return {@code true} if the class carries {@link JmcTrustStrategy}
     */
    private static boolean hasStrategyAnnotation(Class<?> clazz) {
        return clazz.isAnnotationPresent(JmcTrustStrategy.class);
    }

    /**
     * Installs a {@code trust}-strategy constructor on the builder from a method's {@link
     * JmcTrustStrategy}.
     *
     * <p>Builds the base strategy constructor via {@link #getStrategyConstructor}; if the method also
     * carries {@link JmcMeasureGraphCoverage}, wraps it with a coverage-measuring constructor (see
     * {@link #getCoverageStrategyConstructor}). Sets the result as the builder's strategy constructor.
     *
     * @param builder the configuration builder to update
     * @param method the method carrying {@link JmcTrustStrategy}
     * @return the updated builder
     * @throws JmcInvalidConfigurationException if the coverage annotation is misconfigured
     */
    private static JmcCheckerConfiguration.Builder updateBuilderFromAnnotation(
            JmcCheckerConfiguration.Builder builder, Method method)
            throws JmcInvalidConfigurationException {
        JmcTrustStrategy annotation = method.getAnnotation(JmcTrustStrategy.class);
        SchedulingStrategyConfiguration.SchedulingStrategyConstructor constructor =
                getStrategyConstructor(annotation);

        if (method.getAnnotation(JmcMeasureGraphCoverage.class) != null) {
            JmcMeasureGraphCoverage coverageAnnotation =
                    method.getAnnotation(JmcMeasureGraphCoverage.class);
            SchedulingStrategyConfiguration.SchedulingStrategyConstructor measureConstructor =
                    getCoverageStrategyConstructor(coverageAnnotation, constructor);
            return builder.strategyConstructor(measureConstructor);
        } else {
            return builder.strategyConstructor(constructor);
        }
    }

    /**
     * Class-level counterpart of {@link #updateBuilderFromAnnotation(JmcCheckerConfiguration.Builder,
     * Method)}: installs a {@code trust}-strategy constructor from a class's {@link JmcTrustStrategy},
     * optionally wrapped for {@link JmcMeasureGraphCoverage}.
     *
     * @param builder the configuration builder to update
     * @param clazz the class carrying {@link JmcTrustStrategy}
     * @return the updated builder
     * @throws JmcInvalidConfigurationException if the coverage annotation is misconfigured
     */
    private static JmcCheckerConfiguration.Builder updateBuilderFromAnnotation(
            JmcCheckerConfiguration.Builder builder, Class<?> clazz)
            throws JmcInvalidConfigurationException {
        JmcTrustStrategy annotation = clazz.getAnnotation(JmcTrustStrategy.class);
        SchedulingStrategyConfiguration.SchedulingStrategyConstructor constructor =
                getStrategyConstructor(annotation);

        if (clazz.getAnnotation(JmcMeasureGraphCoverage.class) != null) {
            JmcMeasureGraphCoverage coverageAnnotation =
                    clazz.getAnnotation(JmcMeasureGraphCoverage.class);
            SchedulingStrategyConfiguration.SchedulingStrategyConstructor measureConstructor =
                    getCoverageStrategyConstructor(coverageAnnotation, constructor);
            return builder.strategyConstructor(measureConstructor);
        } else {
            return builder.strategyConstructor(constructor);
        }
    }

    /**
     * Wraps a base strategy constructor with graph-coverage measurement configured from a {@link
     * JmcMeasureGraphCoverage} annotation.
     *
     * <p>Returns a constructor that, given a config, builds a {@link MeasureGraphCoverageStrategy}
     * around the base strategy — honoring the annotation's {@code debug}, {@code recordGraphs}, {@code
     * recordPath}, and either a recording {@code frequency} or per-iteration recording. Rejects the
     * invalid combination of both a non-zero {@code recordFrequency} and {@code recordPerIteration}.
     *
     * @param coverageAnnotation the coverage annotation to read settings from
     * @param constructor the base strategy constructor to wrap
     * @return a strategy constructor that adds coverage measurement
     * @throws JmcInvalidConfigurationException if both {@code recordFrequency} and {@code
     *     recordPerIteration} are set
     */
    private static SchedulingStrategyConfiguration.SchedulingStrategyConstructor
    getCoverageStrategyConstructor(
            JmcMeasureGraphCoverage coverageAnnotation,
            SchedulingStrategyConfiguration.SchedulingStrategyConstructor constructor)
            throws JmcInvalidConfigurationException {
        if (coverageAnnotation.recordFrequency() != 0L && coverageAnnotation.recordPerIteration()) {
            throw new JmcInvalidConfigurationException(
                    "Cannot set both recordFrequency and recordPerIteration to true in JmcMeasureGraphCoverage annotation.");
        }
        return (config) -> {
            Duration frequency =
                    Duration.of(
                            coverageAnnotation.recordFrequency(), coverageAnnotation.recordUnit());
            MeasureGraphCoverageStrategyConfig.MeasureGraphCoverageStrategyConfigBuilder builder =
                    MeasureGraphCoverageStrategyConfig.builder()
                            .debug(coverageAnnotation.debug())
                            .recordGraphs(coverageAnnotation.recordGraphs())
                            .recordPath(coverageAnnotation.recordPath());
            if (coverageAnnotation.recordFrequency() != 0L) {
                builder.withFrequency(frequency);
            } else if (coverageAnnotation.recordPerIteration()) {
                builder.recordPerIteration();
            }

            return new MeasureGraphCoverageStrategy(constructor.create(config), builder.build());
        };
    }

    /**
     * Builds a strategy constructor that creates a {@link TrustStrategy} from a {@link
     * JmcTrustStrategy} annotation.
     *
     * <p>The returned constructor uses the annotation's seed, or the checker config's seed when the
     * annotation's seed is {@code 0}, together with the annotation's scheduling policy, debug flag,
     * report path, logger-tree flag, and solver.
     *
     * @param annotation the {@link JmcTrustStrategy} annotation to read settings from
     * @return a strategy constructor producing a {@link TrustStrategy}
     */
    private static SchedulingStrategyConfiguration.SchedulingStrategyConstructor
    getStrategyConstructor(JmcTrustStrategy annotation) {
        return (config) -> {
            long seed = config.getSeed();
            if (annotation.seed() != 0L) {
                seed = annotation.seed();
            }
            return new TrustStrategy(
                    seed,
                    annotation.schedulingPolicy(),
                    annotation.debug(),
                    annotation.reportPath(),
                    annotation.loggerTree(),
                    annotation.solver());
        };
    }
}
