package org.mpi_sws.jmctests;

import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Disabled;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.discovery.ClassSelector;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Writes the test methods that JUnit finds, with all its engines, to a file. One line per method: its
 * state, a tab, and {@code class#method}. A parameterized test is one method. The state is
 *
 * <ul>
 *   <li>{@code disabled} if the method, its class or an enclosing class has {@code @Disabled}. JUnit's
 *       engine skips such a test, the engine of JMC does not;
 *   <li>{@code manual} if the name of the outermost class does not end in {@code Test};
 *   <li>{@code enabled} otherwise.
 * </ul>
 *
 * <p>The class is the one that JUnit runs, not a superclass that declares the method. Two tests with one
 * name are an error, such as overloaded methods or a method that two engines run: the record of the
 * tests that ran could not tell them apart. The exception is a method of the class together with one of a
 * superclass that has the same name and parameters and is not overridden, because it is private or
 * package-private in another package: the engine of JMC runs both, and so does Gradle for this name. They
 * are one line, unless only one of them has {@code @Disabled}, which is an error. A test that is a class and
 * not a method is an error too: the engine of JMC reports a class without test methods in this way.
 *
 * <p>Arguments: the file, and the directories of the compiled tests.
 */
public final class ListTests {

    private static final Pattern ANONYMOUS = Pattern.compile("\\$\\d");

    private ListTests() {}

    public static void main(String[] args) throws Exception {
        List<ClassSelector> classes = new ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            Path root = Path.of(args[i]);
            try (Stream<Path> files = Files.exists(root) ? Files.walk(root) : Stream.empty()) {
                files.map(file -> root.relativize(file).toString())
                        .filter(file -> file.endsWith(".class") && !ANONYMOUS.matcher(file).find())
                        .map(file -> file.substring(0, file.length() - ".class".length()))
                        .map(file -> file.replace(File.separatorChar, '.'))
                        .forEach(name -> classes.add(DiscoverySelectors.selectClass(name)));
            }
        }
        // Class by class: for a directory, the engine of JMC finds only the classes that are annotated.
        TestPlan plan =
                LauncherFactory.create()
                        .discover(
                                LauncherDiscoveryRequestBuilder.request().selectors(classes).build());
        Set<String> lines = new TreeSet<>();
        Map<String, List<TestIdentifier>> named = new HashMap<>();
        for (TestIdentifier root : plan.getRoots()) {
            for (TestIdentifier test : plan.getDescendants(root)) {
                // The class of a JMC test is a container and a test, so only a leaf is such a report.
                if (test.isTest()
                        && plan.getChildren(test).isEmpty()
                        && test.getSource().orElse(null) instanceof ClassSource empty) {
                    throw new IllegalStateException(
                            "a class without test methods: " + empty.getClassName());
                }
                if (test.getSource().orElse(null) instanceof MethodSource method) {
                    String name = nameOf(plan, test).orElseThrow();
                    List<TestIdentifier> others = named.computeIfAbsent(name, n -> new ArrayList<>());
                    for (TestIdentifier other : others) {
                        boolean pair = areOfOneSignature(other, test);
                        if (!pair || isDisabled(other) != isDisabled(test)) {
                            throw new IllegalStateException(
                                    "one name for two tests: "
                                            + other.getUniqueId()
                                            + " and "
                                            + test.getUniqueId()
                                            + (pair ? "; only one of them has @Disabled" : ""));
                        }
                    }
                    others.add(test);
                    lines.add(stateOf(name, method) + "\t" + name);
                }
            }
        }
        if (lines.isEmpty()) {
            throw new IllegalStateException("JUnit finds no test in " + classes.size() + " classes");
        }
        try (PrintStream out = new PrintStream(args[0], StandardCharsets.UTF_8)) {
            lines.forEach(out::println);
        }
    }

    /**
     * Whether two tests of one name are methods of one signature that two classes of a hierarchy declare,
     * found by one engine in one class.
     */
    private static boolean areOfOneSignature(TestIdentifier first, TestIdentifier second) {
        Method one = methodOf(first);
        Method other = methodOf(second);
        return Objects.equals(first.getParentId(), second.getParentId())
                && one.getDeclaringClass() != other.getDeclaringClass()
                && Arrays.equals(one.getParameterTypes(), other.getParameterTypes());
    }

    private static boolean isDisabled(TestIdentifier test) {
        return methodOf(test).isAnnotationPresent(Disabled.class);
    }

    private static Method methodOf(TestIdentifier test) {
        return ((MethodSource) test.getSource().orElseThrow()).getJavaMethod();
    }

    /** The name of a test, or of the parameterized test it is a row of. */
    static Optional<String> nameOf(TestPlan plan, TestIdentifier test) {
        String method = null;
        for (Optional<TestIdentifier> at = Optional.of(test); at.isPresent(); at = plan.getParent(at.get())) {
            TestSource source = at.get().getSource().orElse(null);
            if (method == null && source instanceof MethodSource found) {
                method = found.getMethodName();
            } else if (method != null && source instanceof ClassSource run) {
                return Optional.of(run.getClassName() + "#" + method);
            }
        }
        if (method != null) {
            throw new IllegalStateException("a test without a class: " + test.getUniqueId());
        }
        return Optional.empty();
    }

    private static String stateOf(String name, MethodSource method) throws ClassNotFoundException {
        boolean disabled = method.getJavaMethod().isAnnotationPresent(Disabled.class);
        Class<?> outermost = null;
        ClassLoader loader = ListTests.class.getClassLoader();
        for (Class<?> c = Class.forName(name.substring(0, name.indexOf('#')), false, loader);
                c != null;
                c = c.getEnclosingClass()) {
            disabled |= c.isAnnotationPresent(Disabled.class);
            outermost = c;
        }
        if (disabled) {
            return "disabled";
        }
        return outermost.getName().endsWith("Test") ? "enabled" : "manual";
    }
}
