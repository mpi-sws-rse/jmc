package org.mpi_sws.jmc.integrations.junit5.descriptors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.junit.platform.commons.util.ReflectionUtils;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

import static org.junit.platform.commons.util.ReflectionUtils.HierarchyTraversalMode.TOP_DOWN;

/**
 * A JUnit 5 test descriptor for a JMC test class (a container node in the descriptor tree).
 *
 * <p>The engine creates one of these per discovered JMC test class, as a child of the {@link
 * JmcEngineDescriptor}; its own children are the {@link JmcMethodTestDescriptor}s for the class's
 * test methods, or a single {@link JmcNoTestsDescriptor} if it finds none. It captures the
 * class-level {@link JmcCheckConfiguration} (exposed via {@link #getConfigAnnotation()}) so
 * each child method can fall back to it, and — when constructed with self-discovery —
 * enumerates those method children itself. Its {@link #getType() type} is {@link
 * Type#CONTAINER_AND_TEST}.
 */
public class JmcClassTestDescriptor extends AbstractTestDescriptor {

    /** Logger for discovery diagnostics. */
    private static final Logger LOGGER = LogManager.getLogger(JmcClassTestDescriptor.class);

    /**
     * The class-level {@link JmcCheckConfiguration}, or {@code null} if the class has none (e.g. it is
     * marked only with {@link JmcCheck}). Read by child method descriptors as a fallback config.
     */
    private JmcCheckConfiguration config;
    /** The test class this descriptor represents. */
    private final Class<?> testClass;

    /**
     * Builds a class descriptor for {@code testClass} under {@code parent}.
     *
     * <p>Sets the unique id (parent's id + {@code ("class", className)}), the simple class name as the
     * display name, and a {@link ClassSource}. It resolves the class-level configuration: if the class
     * carries {@link JmcCheckConfiguration} or {@link JmcCheck}, {@link #config} is set to the {@link
     * JmcCheckConfiguration} annotation (which is {@code null} when only {@link JmcCheck} is present).
     * When {@code selfDiscovery} is {@code true}, it immediately discovers its method children via
     * {@link #discoverChildren()}.
     *
     * @param testClass the JMC test class to describe
     * @param parent the parent descriptor (typically the {@link JmcEngineDescriptor})
     * @param selfDiscovery whether to enumerate this class's test methods in the constructor
     * @throws JmcCheckerException if the descriptor cannot be built
     */
    public JmcClassTestDescriptor(Class<?> testClass, TestDescriptor parent, boolean selfDiscovery)
            throws JmcCheckerException {
        super(
                parent.getUniqueId().append("class", testClass.getName()),
                testClass.getSimpleName(),
                ClassSource.from(testClass));
        this.testClass = testClass;
        setParent(parent);

        // Resolving class level configuration
        JmcCheckConfiguration annotation = testClass.getAnnotation(JmcCheckConfiguration.class);
        JmcCheck jmcCheckAnnotation = testClass.getAnnotation(JmcCheck.class);
        if (annotation != null || jmcCheckAnnotation != null) {
            this.config = annotation;
        }
        if (selfDiscovery) {
            discoverChildren();
        }
    }

    /**
     * Returns the class-level {@link JmcCheckConfiguration}, used by {@link JmcMethodTestDescriptor} as
     * a fallback when a method has no configuration of its own.
     *
     * @return the class-level configuration annotation, or {@code null} if there is none
     */
    public JmcCheckConfiguration getConfigAnnotation() {
        return config;
    }

    /**
     * @return the test class; it can inherit test methods from its superclasses
     */
    Class<?> getTestClass() {
        return testClass;
    }

    /**
     * Enumerates this class's test methods and adds a {@link JmcMethodTestDescriptor} child for each.
     *
     * <p>The methods are those of {@link JmcDescriptorUtil#findTestMethods}. If there is none, it adds a
     * {@link JmcNoTestsDescriptor}, which fails, so that an annotated class without tests does not
     * count as a success. Called from the constructor when self-discovery is requested.
     */
    private void discoverChildren() {
        warnOfMethodsWithResult();
        warnOfReplacedTests(testClass);
        JmcDescriptorUtil.findTestMethods(testClass)
                .forEach(
                        method -> {
                            addChild(new JmcMethodTestDescriptor(method, this));
                        });
        if (getChildren().isEmpty()) {
            addChild(new JmcNoTestsDescriptor(testClass, this));
        }
    }

    /**
     * Logs a warning that names the annotated default methods of interfaces that are not run because a
     * method that is no test replaces them (see {@link JmcDescriptorUtil#findReplacedTests}).
     *
     * @param testClass the class that is searched for tests
     */
    public static void warnOfReplacedTests(Class<?> testClass) {
        List<String> replaced =
                JmcDescriptorUtil.findReplacedTests(testClass).stream()
                        .map(method -> method.getDeclaringClass().getName() + "." + method.getName())
                        .toList();
        if (!replaced.isEmpty()) {
            LOGGER.warn(
                    "{}: these methods of interfaces are not run as tests, because a call of them runs"
                            + " another method, which is no test: {}. That one needs the annotation.",
                    testClass.getName(),
                    String.join(", ", replaced));
        }
    }

    /**
     * Logs a warning that names the methods that {@link JmcCheckConfiguration} on the class does not
     * make tests only because they return a value. Such a method can be meant as a test, above all in
     * Scala, where the result type of a method can be left out. Inherited methods are named too, because
     * they would be tests if they returned nothing. Static methods and overrides of the methods of
     * {@link Object}, such as {@code toString}, are not named: they would be no tests in any case, or
     * are not meant as tests. The same holds for getters of a field (see {@link #isGetter}) and tests of
     * another engine.
     */
    private void warnOfMethodsWithResult() {
        if (!testClass.isAnnotationPresent(JmcCheckConfiguration.class)) {
            return;
        }
        List<String> leftOut =
                ReflectionUtils.findMethods(
                                testClass,
                                method ->
                                        !JmcDescriptorUtil.isTestMethod(testClass, method)
                                                && returnsValueWithoutParameters(method)
                                                && !isGetter(method)
                                                && !JmcDescriptorUtil.isTestOfAnotherEngine(method),
                                TOP_DOWN)
                        .stream()
                        .map(Method::getName)
                        .distinct()
                        .toList();
        if (!leftOut.isEmpty()) {
            LOGGER.warn(
                    "{}: these methods return a value and are not run as tests: {}. A test returns void"
                            + " or has the annotation @JmcCheck.",
                    testClass.getName(),
                    String.join(", ", leftOut));
        }
    }

    /**
     * Whether a method of the program is not private and not static, has no parameters, returns a value
     * and does not override a method of {@link Object}.
     */
    private static boolean returnsValueWithoutParameters(Method method) {
        return !method.isSynthetic()
                && !Modifier.isPrivate(method.getModifiers())
                && !Modifier.isStatic(method.getModifiers())
                && method.getParameterCount() == 0
                && method.getReturnType() != void.class
                && Arrays.stream(Object.class.getDeclaredMethods())
                        .noneMatch(ofObject -> JmcDescriptorUtil.haveSameSignature(ofObject, method));
    }

    /**
     * Whether a method without parameters reads a field {@code x} of its class that has the type of its
     * result: {@code x()}, as Scala makes for a {@code val} or a {@code var}, or {@code getX()} or {@code
     * isX()}, as in Java and Kotlin. The field of a lazy value of Scala can be called {@code x$...} and
     * have another type. A method {@code f$default$1()}, which Scala makes for the default value of a
     * parameter, counts too.
     */
    private static boolean isGetter(Method method) {
        String name = method.getName();
        if (name.matches(".*\\$default\\$\\d+")) {
            return true;
        }
        Field[] fields;
        try {
            fields = method.getDeclaringClass().getDeclaredFields();
        } catch (NoClassDefFoundError e) {
            // The class of a field is missing. That must not end the discovery.
            return false;
        }
        String property = propertyOf(name);
        for (Field field : fields) {
            String fieldName = field.getName();
            if (fieldName.startsWith(name + "$")) {
                return true;
            }
            if (field.getType() == method.getReturnType()
                    && (fieldName.equals(name)
                            || fieldName.equals(property)
                            || fieldName.equals(startingInLowerCase(property)))) {
                return true;
            }
        }
        return false;
    }

    /** {@code X} for a method {@code getX} or {@code isX}, otherwise the name of the method. */
    private static String propertyOf(String method) {
        for (String prefix : List.of("get", "is")) {
            if (method.startsWith(prefix)
                    && method.length() > prefix.length()
                    && !Character.isLowerCase(method.charAt(prefix.length()))) {
                return method.substring(prefix.length());
            }
        }
        return method;
    }

    private static String startingInLowerCase(String name) {
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * Adds a test of this class. A test that is there already is not added again. For another test with
     * the same unique id it adds a {@link JmcSameIdDescriptor}, which fails; the test would be lost
     * otherwise. An exception here would end the discovery of all engines.
     *
     * @param child the descriptor to add
     */
    @Override
    public void addChild(TestDescriptor child) {
        for (TestDescriptor known : getChildren()) {
            if (known.equals(child)) {
                if (known instanceof JmcMethodTestDescriptor knownTest
                        && child instanceof JmcMethodTestDescriptor test
                        && !knownTest.getTestMethod().equals(test.getTestMethod())) {
                    super.addChild(
                            new JmcSameIdDescriptor(
                                    knownTest.getTestMethod(), test.getTestMethod(), this));
                }
                return;
            }
        }
        super.addChild(child);
    }

    /**
     * @return {@link Type#CONTAINER_AND_TEST} — this node both contains method tests and is itself
     *     addressable as a test
     */
    @Override
    public Type getType() {
        return Type.CONTAINER_AND_TEST;
    }
}
