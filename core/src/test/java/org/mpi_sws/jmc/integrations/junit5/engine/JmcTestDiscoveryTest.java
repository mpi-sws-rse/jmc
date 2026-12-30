package org.mpi_sws.jmc.integrations.junit5.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.commons.JUnitException;
import org.junit.platform.engine.DiscoverySelector;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherConfig;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Which methods {@link JmcTestEngine} finds as tests, which of them it runs, and what it reports for
 * a method or a class that cannot run.
 *
 * <p>Several sample classes fail on purpose. They are source text that is compiled into a temporary
 * directory, so they are not among the compiled tests of the build and no other run finds them. The
 * engine is started by a launcher of its own, without the engines and listeners of the class path.
 */
class JmcTestDiscoveryTest {

    private static final Duration LIMIT = Duration.ofSeconds(60);

    private static final String CONFIG = "@JmcCheckConfiguration(numIterations = 1) ";
    private static final String CHECK = "@JmcCheck ";
    private static final String EXPECT_FAILURE = "@JmcExpectAssertionFailure ";
    private static final String NO_ANNOTATION = "";
    private static final String IMPORTS =
            "import java.util.*;\nimport org.mpi_sws.jmc.annotations.*;\n";
    private static final String TRUST =
            "@org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy ";
    private static final int TRUST_EXECUTIONS = 2;

    /** The annotations for test methods, other than the two that make a test on their own. */
    private static final List<String> MARKS =
            List.of(
                    EXPECT_FAILURE,
                    "@JmcExpectExecutions(1) ",
                    "@JmcTimeout(20) ",
                    "@JmcReplay ",
                    TRUST,
                    "@org.mpi_sws.jmc.annotations.strategies.JmcEstimationStrategy ",
                    "@org.mpi_sws.jmc.annotations.strategies.JmcMeasureGraphCoverage ");

    @TempDir Path dir;

    private URLClassLoader samples;

    @AfterEach
    void closeSamples() throws Exception {
        if (samples != null) {
            samples.close();
        }
    }

    // Class with the annotation

    @Test
    void annotatedClass_findsAndRunsTheMethodsThatCanBeTests() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void realTest() { LOG.add(\"realTest\"); }",
                        "public void helper() { LOG.add(\"helper\"); }",
                        "protected void protectedHelper() { LOG.add(\"protectedHelper\"); }",
                        "void packageHelper() { LOG.add(\"packageHelper\"); }",
                        "private void privateMethod() { LOG.add(\"privateMethod\"); }",
                        "public static void staticMethod() { LOG.add(\"staticMethod\"); }",
                        "public void withParameter(int x) { LOG.add(\"withParameter\"); }",
                        "public int returnsInt() { LOG.add(\"returnsInt\"); return 1; }",
                        "public Runnable returnsLambda() { return () -> LOG.add(\"lambda\"); }");
        assertTrue(
                Arrays.stream(sample.getDeclaredMethods()).anyMatch(Method::isSynthetic),
                "the sample has no synthetic method");

        Run run = run(DiscoverySelectors.selectClass(sample));

        List<String> tests =
                List.of("helper()", "packageHelper()", "protectedHelper()", "realTest()");
        assertEquals(tests, run.found);
        assertEquals(allSuccessful(tests), run.resultsByMethod());
        assertEquals(
                List.of("helper", "packageHelper", "protectedHelper", "realTest"),
                log(sample).stream().filter(entry -> !entry.equals("new")).sorted().toList());
    }

    /** For a public method of a superclass that is not public, the compiler adds a bridge method. */
    @Test
    void annotatedClass_findsAnInheritedMethodOnceAndNotItsBridge() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        CONFIG,
                        "Base",
                        "class Base { public void inherited() {} }",
                        "public void own() {}");
        assertTrue(sample.getDeclaredMethod("inherited").isBridge(), "the sample has no bridge");

        TestPlan plan = discover(launcher(), DiscoverySelectors.selectClass(sample));

        assertEquals(List.of("inherited()", "own()"), found(plan));
    }

    @Test
    void annotatedClass_warnsOfALeftOutMethodThatReturnsAValue() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void voidMethod() { LOG.add(\"voidMethod\"); }",
                        "public int publicValue() { LOG.add(\"publicValue\"); return 1; }",
                        "String packageValue() { LOG.add(\"packageValue\"); return null; }");

        WarningCapture capture = new WarningCapture();
        Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

        assertEquals(List.of("voidMethod()"), run.found);
        assertAllSuccessful(run);
        assertEquals(List.of("new", "voidMethod"), log(sample));
        assertTrue(capture.names("publicValue"), "warnings: " + capture.warnings);
        assertTrue(capture.names("packageValue"), "warnings: " + capture.warnings);
        assertFalse(capture.names("voidMethod"), "warnings: " + capture.warnings);
    }

    @Test
    void annotatedClass_warnsOfAnInheritedMethodThatReturnsAValue() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        CONFIG,
                        "Base",
                        "public class Base { public int inheritedValue() { return 1; } }",
                        "public void voidMethod() {}");

        WarningCapture capture = new WarningCapture();
        Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

        assertEquals(List.of("voidMethod()"), run.found);
        assertTrue(capture.names("inheritedValue"), "warnings: " + capture.warnings);
    }

    /** The class has a method that is named, so the search for such methods has taken place. */
    @Test
    void annotatedClass_doesNotWarnOfStaticMethodsAndMethodsOfObject() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void voidMethod() {}",
                        "public int leftOut() { return 1; }",
                        "public static int staticValue() { return 1; }",
                        "@Override public String toString() { return \"\"; }",
                        "@Override public int hashCode() { return 1; }",
                        "@Override public Sample clone() { return this; }");

        WarningCapture capture = new WarningCapture();
        Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

        assertEquals(List.of("voidMethod()"), run.found);
        assertTrue(capture.names("leftOut"), "warnings: " + capture.warnings);
        for (String method : List.of("staticValue", "toString", "hashCode", "clone")) {
            assertFalse(capture.names(method), "warnings: " + capture.warnings);
        }
    }

    /**
     * An accessor returns a field of its class, as those that Scala makes and getters do. A method
     * that only looks like one is named, and so is one that can be meant as a test.
     */
    @Test
    void annotatedClass_doesNotWarnOfAccessors() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        CONFIG,
                        "Base",
                        "public class Base {\n"
                                + "private final Object ofBase = new Object();\n"
                                + "public Object ofBase() { return ofBase; }\n"
                                + "}",
                        "private final Object guard = new Object();",
                        "public Object guard() { return guard; }",
                        "private int count;",
                        "public int getCount() { return count; }",
                        "private boolean ready;",
                        "public boolean isReady() { return ready; }",
                        "private final String sizeValue = \"\";",
                        "public int sizeValue() { return 1; }",
                        "public int getMore() { return 1; }",
                        "public boolean testX() { return true; }",
                        "public void voidMethod() {}");

        WarningCapture capture = new WarningCapture();
        Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

        assertEquals(List.of("voidMethod()"), run.found);
        for (String method : List.of("testX", "getMore", "sizeValue")) {
            assertTrue(capture.names(method), method + " in warnings: " + capture.warnings);
        }
        for (String accessor : List.of("guard", "ofBase", "getCount", "isReady")) {
            assertFalse(capture.names(accessor), accessor + " in warnings: " + capture.warnings);
        }
    }

    /** A test factory of JUnit Jupiter has to return a value. */
    @Test
    void annotatedClass_doesNotWarnOfATestFactory() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void voidMethod() {}",
                        "public boolean testX() { return true; }",
                        "@org.junit.jupiter.api.TestFactory",
                        "public Object madeByFactory() { return null; }");

        WarningCapture capture = new WarningCapture();
        Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

        assertEquals(List.of("voidMethod()"), run.found);
        assertTrue(capture.names("testX"), "warnings: " + capture.warnings);
        assertFalse(capture.names("madeByFactory"), "warnings: " + capture.warnings);
    }

    @Test
    void annotatedClass_doesNotWarnOfOtherMethods() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void voidMethod() {}",
                        "private int privateValue() { return 1; }",
                        "private Runnable privateLambda() { return () -> LOG.add(\"lambda\"); }",
                        "private java.util.function.IntSupplier privateInt() { return () -> 1; }",
                        "public int withParameter(int x) { return x; }",
                        CONFIG + "public int annotatedValue() { return 1; }");
        List<String> synthetic =
                Arrays.stream(sample.getDeclaredMethods())
                        .filter(m -> m.isSynthetic() && m.getParameterCount() == 0)
                        .filter(m -> m.getReturnType() != void.class)
                        .map(Method::getName)
                        .toList();
        assertFalse(synthetic.isEmpty(), "the sample has no synthetic method that returns a value");

        WarningCapture capture = new WarningCapture();
        Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

        assertEquals(List.of("annotatedValue()", "voidMethod()"), run.found);
        for (Method method : sample.getDeclaredMethods()) {
            assertFalse(
                    capture.names(method.getName()),
                    method + " is named in the warnings: " + capture.warnings);
        }
    }

    @Test
    void annotatedMethod_isATestAlsoIfItIsPrivateOrReturnsAValue() throws Exception {
        for (String onClass : List.of(NO_ANNOTATION, CONFIG)) {
            Class<?> sample =
                    compile(
                            onClass,
                            CONFIG + "private void privateTest() { LOG.add(\"privateTest\"); }",
                            CONFIG + "public int intTest() { LOG.add(\"intTest\"); return 1; }");

            Run run = run(DiscoverySelectors.selectClass(sample));

            List<String> tests = List.of("intTest()", "privateTest()");
            assertEquals(tests, run.found);
            assertEquals(allSuccessful(tests), run.resultsByMethod());
            assertTrue(log(sample).containsAll(List.of("intTest", "privateTest")));
        }
    }

    // Method with another annotation of JMC

    @Test
    void markedMethodOfAnnotatedClass_isFoundAlsoIfItIsPrivateOrReturnsAValue() throws Exception {
        for (String mark : MARKS) {
            Class<?> sample =
                    compile(
                            CONFIG,
                            mark + "private void privateTest() {}",
                            mark + "public int intTest() { return 1; }",
                            "private void privateMethod() {}",
                            "public int returnsInt() { return 1; }");

            TestPlan plan = discover(launcher(), DiscoverySelectors.selectClass(sample));

            assertEquals(List.of("intTest()", "privateTest()"), found(plan), mark);
        }
    }

    @Test
    void markedMethodOfAnnotatedClass_isRunAlsoIfItIsPrivateOrReturnsAValue() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        EXPECT_FAILURE + "private void failing() { throw new AssertionError(); }",
                        "@JmcTimeout(20) private void timed() { LOG.add(\"timed\"); }",
                        "@JmcExpectExecutions(1) public int counted() { LOG.add(\"counted\"); return 1; }",
                        "private void privateMethod() { LOG.add(\"privateMethod\"); }");

        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(List.of("counted()", "failing()", "timed()"), run.found);
        assertEquals(allSuccessful(run.found), run.resultsByMethod());
        assertTrue(log(sample).containsAll(List.of("counted", "timed")));
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("failing"));
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("counted"));
    }

    @Test
    void markedStaticMethodOfAnnotatedClass_fails() throws Exception {
        for (String mark : MARKS) {
            assertFailsWithoutRunning(CONFIG, mark, "static void target()", "static");
        }
    }

    @Test
    void markedMethodWithParameterOfAnnotatedClass_fails() throws Exception {
        for (String mark : MARKS) {
            assertFailsWithoutRunning(CONFIG, mark, "void target(int x)", "parameter");
        }
    }

    @Test
    void markedMethodOfAClassWithoutAnnotation_isNotFound() throws Exception {
        for (String mark : MARKS) {
            Class<?> sample = compile(NO_ANNOTATION, mark + "public void method() {}");
            assertEquals(
                    List.of(),
                    found(discover(launcher(), DiscoverySelectors.selectClass(sample))),
                    mark);
        }
    }

    // Annotated method that cannot run

    @Test
    void annotatedStaticMethod_fails() throws Exception {
        assertFailsWithoutRunning(NO_ANNOTATION, CONFIG, "static void target()", "static");
    }

    @Test
    void annotatedStaticMethodOfAnnotatedClass_fails() throws Exception {
        assertFailsWithoutRunning(CONFIG, CONFIG, "static void target()", "static");
    }

    @Test
    void staticMethodWithJmcCheck_fails() throws Exception {
        assertFailsWithoutRunning(NO_ANNOTATION, CHECK, "static void target()", "static");
    }

    @Test
    void annotatedStaticMethodThatExpectsAFailure_fails() throws Exception {
        assertFailsWithoutRunning(
                NO_ANNOTATION, CONFIG + EXPECT_FAILURE, "static void target()", "static");
    }

    @Test
    void annotatedMethodWithParameter_fails() throws Exception {
        assertFailsWithoutRunning(NO_ANNOTATION, CONFIG, "void target(int x)", "parameter");
    }

    @Test
    void annotatedMethodWithParameterOfAnnotatedClass_fails() throws Exception {
        assertFailsWithoutRunning(CONFIG, CONFIG, "void target(int x)", "parameter");
    }

    @Test
    void methodWithParameterWithJmcCheck_fails() throws Exception {
        assertFailsWithoutRunning(NO_ANNOTATION, CHECK, "void target(int x)", "parameter");
    }

    @Test
    void annotatedMethodWithParameterThatExpectsAFailure_fails() throws Exception {
        assertFailsWithoutRunning(
                NO_ANNOTATION, CONFIG + EXPECT_FAILURE, "void target(int x)", "parameter");
    }

    /**
     * The sample has one method, whose body fails with an assertion: if it ran, a test that expects a
     * failure would succeed.
     */
    private void assertFailsWithoutRunning(
            String onClass, String onMethod, String method, String reason) throws Exception {
        Class<?> sample =
                compile(
                        onClass,
                        onMethod
                                + "public "
                                + method
                                + " { LOG.add(\"target\"); throw new AssertionError(\"ran\"); }");

        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(1, run.found.size(), "found: " + run.found);
        assertEquals(1, run.results.size(), "results: " + run.results);
        Result result = run.results.values().iterator().next();
        assertEquals(TestExecutionResult.Status.FAILED, result.status);
        assertNotNull(result.message, "the failure has no message");
        assertTrue(result.message.contains("target"), "no method name: " + result.message);
        assertTrue(result.message.contains(reason), "no reason: " + result.message);
        assertEquals(List.of(), log(sample), "the constructor or the method ran");
    }

    // Annotated class without a test

    @Test
    void annotatedClassInWhichNoMethodQualifies_isOneFailedTest() throws Exception {
        assertOneFailureThatNamesTheClass(
                compile(
                        CONFIG,
                        "private void privateMethod() {}",
                        "public static void staticMethod() {}",
                        "public void withParameter(int x) {}",
                        "public int returnsInt() { return 1; }"));
    }

    @Test
    void annotatedClassWithoutMethods_isOneFailedTest() throws Exception {
        assertOneFailureThatNamesTheClass(compile(CONFIG));
    }

    @Test
    void classWithJmcCheckAndNoAnnotatedMethod_isOneFailedTest() throws Exception {
        assertOneFailureThatNamesTheClass(compile(CHECK, "public void helper() {}"));
    }

    private void assertOneFailureThatNamesTheClass(Class<?> sample) {
        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(List.of(), run.found);
        assertEquals(1, run.results.size(), "results: " + run.results);
        Result result = run.results.values().iterator().next();
        assertEquals(TestExecutionResult.Status.FAILED, result.status);
        assertNotNull(result.message, "the failure has no message");
        assertTrue(
                result.message.contains(sample.getSimpleName()),
                "no class name: " + result.message);
    }

    // Selection of a method

    @Test
    void selectedTestOfAnnotatedClass_isRunAlone() throws Exception {
        Class<?> sample =
                compile(CONFIG, "public void first() {}", "public void second() {}");
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("first"));
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("second"));
    }

    @Test
    void selectedAnnotatedMethod_isRunAlone() throws Exception {
        Class<?> sample =
                compile(
                        NO_ANNOTATION,
                        CONFIG + "public void first() {}",
                        CONFIG + "public void second() { throw new AssertionError(\"second\"); }",
                        CONFIG + "public static void third() {}");
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("first"));
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("second"));
        assertSameAsInTheClass(sample, sample.getDeclaredMethod("third"));
    }

    @Test
    void selectedMethodThatIsNoTestOfAnnotatedClass_isNotFound() throws Exception {
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void realTest() {}",
                        "private void privateMethod() {}",
                        "public static void staticMethod() {}",
                        "public void withParameter(int x) {}",
                        "public int returnsInt() { return 1; }");
        assertNotFound(sample, sample.getDeclaredMethod("privateMethod"));
        assertNotFound(sample, sample.getDeclaredMethod("staticMethod"));
        assertNotFound(sample, sample.getDeclaredMethod("withParameter", int.class));
        assertNotFound(sample, sample.getDeclaredMethod("returnsInt"));
    }

    @Test
    void selectedMethodWithoutAnnotation_isNotFound() throws Exception {
        Class<?> sample =
                compile(NO_ANNOTATION, CONFIG + "public void realTest() {}", "public void helper() {}");
        assertNotFound(sample, sample.getDeclaredMethod("helper"));
    }

    /**
     * For a public method of a superclass that is not public, the compiler adds a bridge method with
     * the same annotations. JUnit's search by name finds the bridge.
     */
    @Test
    void selectedBridgeMethod_isTheInheritedTest() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> sample =
                    compileWithSuperclass(
                            onClass,
                            "Base",
                            "class Base { " + CONFIG + "public void inherited() {} }",
                            CONFIG + "public void own() {}");
            Method bridge = sample.getDeclaredMethod("inherited");
            assertTrue(bridge.isBridge(), "the sample has no bridge");

            Map<String, Result> expected =
                    run(DiscoverySelectors.selectClass(sample)).of(bridge);
            assertEquals(1, expected.size(), "results in the class: " + expected);

            for (DiscoverySelector selector :
                    List.of(
                            DiscoverySelectors.selectMethod(sample, "inherited"),
                            DiscoverySelectors.selectMethod(sample, bridge))) {
                Run selected = run(selector);
                assertEquals(List.of("inherited()"), selected.found, selector.toString());
                assertEquals(expected, selected.results, selector.toString());
            }
        }
    }

    @Test
    void selectedBridgeOfAMethodThatIsNoTest_isNotFound() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        NO_ANNOTATION,
                        "Base",
                        "class Base { public void inherited() {} }",
                        CONFIG + "public void realTest() {}");
        Method bridge = sample.getDeclaredMethod("inherited");
        assertTrue(bridge.isBridge(), "the sample has no bridge");
        assertNotFound(sample, bridge);
    }

    /** The class has two methods of this name: the override and its bridge. */
    @Test
    void selectedBridgeOfAnOverrideWithAnotherReturnType_isTheOverride() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        NO_ANNOTATION,
                        "Base",
                        "public class Base { public Object make() { return null; } }",
                        CONFIG + "@Override public String make() { LOG.add(\"make\"); return null; }");
        List<Method> methods =
                Arrays.stream(sample.getDeclaredMethods())
                        .filter(method -> method.getName().equals("make"))
                        .toList();
        assertEquals(2, methods.size(), "the sample has no bridge");
        for (Method method : methods) {
            assertSameAsInTheClass(sample, method);
        }
    }

    @Test
    void selectedMethodThatIsNoTest_isNamedInAWarningIfTheClassHasJmcTests() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> sample =
                    compile(
                            onClass,
                            CONFIG + "public void realTest() {}",
                            "private void selectedHelper() {}");
            assertEquals(List.of(), warningsOfSelection(sample, "realTest"));
            List<String> warnings = warningsOfSelection(sample, "selectedHelper");
            assertTrue(
                    warnings.stream().anyMatch(warning -> warning.contains("selectedHelper")),
                    "warnings: " + warnings);
        }
    }

    /** The method can be a test of another engine, which gets the same selection. */
    @Test
    void selectedMethodOfAClassWithoutJmcTests_causesNoWarning() throws Exception {
        Class<?> sample = compile(NO_ANNOTATION, "public void selectedHelper() {}");
        assertEquals(List.of(), warningsOfSelection(sample, "selectedHelper"));
    }

    @Test
    void selectedTestOfAnotherEngine_causesNoWarning() throws Exception {
        String jupiter = "@org.junit.jupiter.api.";
        for (String test :
                List.of(
                        jupiter + "Test public void ofJupiter() {}",
                        jupiter + "RepeatedTest(2) public void ofJupiter() {}")) {
            Class<?> sample =
                    compile(NO_ANNOTATION, CONFIG + "public void realTest() {}", test);
            assertNotFound(sample, sample.getDeclaredMethod("ofJupiter"));
            assertEquals(List.of(), warningsOfSelection(sample, "ofJupiter"), test);
        }
        // with the annotation on the class, a method that returns nothing would be a test of JMC too
        Class<?> sample =
                compile(
                        CONFIG,
                        "public void realTest() {}",
                        jupiter + "TestFactory public Object ofJupiter() { return null; }");
        assertNotFound(sample, sample.getDeclaredMethod("ofJupiter"));
        assertEquals(List.of(), warningsOfSelection(sample, "ofJupiter"));
    }

    private static List<String> warningsOfSelection(Class<?> sample, String method) {
        WarningCapture capture = new WarningCapture();
        capture.around(
                () -> discover(launcher(), DiscoverySelectors.selectMethod(sample, method)));
        return List.copyOf(capture.warnings);
    }

    /** The engine does not support this selection; those of other engines do not concern it. */
    @Test
    void selectedUniqueId_isNamedInAWarningIfItIsOfThisEngine() throws Exception {
        compile(NO_ANNOTATION, CONFIG + "public void realTest() {}");
        String test = "/[class:samples.Sample]/[method:realTest]";
        List<String> own = warningsOfSelectedId("[engine:jmc-test-engine]" + test);
        assertTrue(
                own.stream().anyMatch(warning -> warning.contains("samples.Sample")),
                "warnings: " + own);
        assertEquals(List.of(), warningsOfSelectedId("[engine:junit-jupiter]" + test));
    }

    private static List<String> warningsOfSelectedId(String id) {
        WarningCapture capture = new WarningCapture();
        capture.around(() -> discover(launcher(), DiscoverySelectors.selectUniqueId(id)));
        return List.copyOf(capture.warnings);
    }

    @Test
    void twoSelectedMethodsOfOneClass_areBothRun() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            String onMethod = onClass.equals(CONFIG) ? NO_ANNOTATION : CONFIG;
            Class<?> sample =
                    compile(
                            onClass,
                            onMethod + "public void first() {}",
                            onMethod + "public void second() {}",
                            onMethod + "public void third() {}");
            Method first = sample.getDeclaredMethod("first");
            Method second = sample.getDeclaredMethod("second");

            Run ofTheClass = run(DiscoverySelectors.selectClass(sample));
            Run ofTheMethods =
                    run(
                            DiscoverySelectors.selectMethod(sample, first),
                            DiscoverySelectors.selectMethod(sample, second));

            assertEquals(List.of("first()", "second()"), ofTheMethods.found);
            Map<String, Result> expected = new TreeMap<>(ofTheClass.of(first));
            expected.putAll(ofTheClass.of(second));
            assertEquals(2, expected.size());
            assertEquals(expected, ofTheMethods.results);
        }
    }

    @Test
    void annotatedMethodsOfOneName_areTwoTests() throws Exception {
        for (String onClass : List.of(NO_ANNOTATION, CONFIG)) {
            Class<?> sample =
                    compile(
                            onClass,
                            CONFIG + "public void same() {}",
                            CONFIG + "public void same(int x) {}",
                            CONFIG + "public void same(String x) {}");

            Run run = run(DiscoverySelectors.selectClass(sample));

            assertEquals(List.of("same()", "same(int)", "same(java.lang.String)"), run.found);
            assertEquals(3, run.results.size(), "results: " + run.results);
            assertSameAsInTheClass(sample, sample.getDeclaredMethod("same"));
            assertSameAsInTheClass(sample, sample.getDeclaredMethod("same", int.class));
            assertSameAsInTheClass(sample, sample.getDeclaredMethod("same", String.class));
        }
    }

    @Test
    void methodSelectedTogetherWithItsClass_isRunOnce() throws Exception {
        Class<?> sample =
                compile(CONFIG, "public void first() {}", "public void second() {}");

        Run run =
                run(
                        DiscoverySelectors.selectClass(sample),
                        DiscoverySelectors.selectMethod(sample, "first"));

        assertEquals(List.of("first()", "second()"), run.found);
        assertEquals(2, log(sample).size(), "one instance for each test: " + log(sample));
    }

    /** The method is one test of its class, and its selection gives this test with this result. */
    private void assertSameAsInTheClass(Class<?> sample, Method method) {
        Map<String, Result> expected = run(DiscoverySelectors.selectClass(sample)).of(method);
        assertEquals(1, expected.size(), "results of " + method + " in the class: " + expected);

        Run selected = run(DiscoverySelectors.selectMethod(sample, method));

        assertEquals(List.of(signature(method)), selected.found);
        assertEquals(expected, selected.results);
    }

    private void assertNotFound(Class<?> sample, Method method) {
        Run ofTheClass = run(DiscoverySelectors.selectClass(sample));
        assertEquals(List.of("realTest()"), ofTheClass.found);

        Run selected = run(DiscoverySelectors.selectMethod(sample, method));

        assertEquals(List.of(), selected.found);
        assertEquals(Map.of(), selected.results);
    }

    // Inherited methods

    @Test
    void defaultMethodOfAnInterface_runsOnTheSelectedClass() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        CONFIG,
                        "Object implements Base",
                        "public interface Base {\n"
                                + "    default void inherited() { hook(); }\n"
                                + "    int hook();\n"
                                + "}",
                        "@Override public int hook() {",
                        "    LOG.add(\"hook of \" + getClass().getSimpleName());",
                        "    return 0;",
                        "}");

        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(List.of("inherited()"), run.found);
        assertAllSuccessful(run);
        assertEquals(List.of("new", "hook of Sample"), log(sample));
    }

    @Test
    void overrideWithoutAnnotationInAClassWithoutAnnotation_isNotFound() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        NO_ANNOTATION,
                        "Base",
                        "public class Base { " + CONFIG + "public void inherited() {} }",
                        "@Override public void inherited() { LOG.add(\"override\"); }");
        for (DiscoverySelector selector :
                List.of(
                        DiscoverySelectors.selectClass(sample),
                        DiscoverySelectors.selectMethod(
                                sample, sample.getDeclaredMethod("inherited")))) {
            Run run = run(selector);
            assertEquals(List.of(), run.found, selector.toString());
            assertEquals(Map.of(), run.results, selector.toString());
        }
        assertEquals(List.of(), log(sample));
    }

    @Test
    void sourceOfAnInheritedTest_namesTheSelectedClass() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> sample =
                    compileWithSuperclass(
                            onClass,
                            "Base",
                            "public class Base { " + CONFIG + "public void inherited() {} }");
            for (DiscoverySelector selector :
                    List.of(
                            DiscoverySelectors.selectClass(sample),
                            DiscoverySelectors.selectMethod(
                                    sample, sample.getMethod("inherited")))) {
                TestPlan plan = discover(launcher(), selector);
                List<String> sources =
                        plan.getRoots().stream()
                                .flatMap(root -> plan.getDescendants(root).stream())
                                .map(test -> test.getSource().orElse(null))
                                .filter(MethodSource.class::isInstance)
                                .map(MethodSource.class::cast)
                                .map(source -> source.getClassName() + "#" + source.getMethodName())
                                .toList();
                assertEquals(
                        List.of(sample.getName() + "#inherited"), sources, selector.toString());
            }
        }
    }

    // Two tests of one signature in a class and its superclass

    @Test
    void packagePrivateTestsOfOneSignatureInTwoPackages_areBothReported() throws Exception {
        assertBothReported(NO_ANNOTATION, CONFIG, "b", "");
        assertBothReported(CONFIG, CONFIG, "b", "");
        assertBothReported(CONFIG, NO_ANNOTATION, "b", "");
    }

    @Test
    void privateTestsOfOneSignature_areBothReported() throws Exception {
        assertBothReported(NO_ANNOTATION, CONFIG, "b", "private ");
        assertBothReported(NO_ANNOTATION, CONFIG, "a", "private ");
        assertBothReported(CONFIG, CONFIG, "a", "private ");
    }

    /** In one package the method of the subclass overrides the other, so there is one test. */
    @Test
    void overriddenTest_isNotReported() throws Exception {
        for (String onClass : List.of(NO_ANNOTATION, CONFIG)) {
            Class<?> sub = compileSubclass(onClass, CONFIG, "a", "", "Base");
            Run run = run(DiscoverySelectors.selectClass(sub));
            assertEquals(List.of("same()"), run.found);
            assertAllSuccessful(run);
            assertEquals(List.of("Sub"), log(sub));
        }
    }

    /** The test of the subclass keeps the plain name; the violation tells which one it is. */
    @Test
    void hiddenTest_isDisplayedWithItsDeclaringClass() throws Exception {
        for (String visibility : List.of("", "private ")) {
            Class<?> sub = compileSubclass(NO_ANNOTATION, CONFIG, "b", visibility, "Sub");
            DiscoverySelector selector = DiscoverySelectors.selectClass(sub);

            Map<String, String> idByName = idByDisplayName(selector);

            assertEquals(Set.of("a.Base.same", "same"), idByName.keySet());
            Map<String, Result> results = run(selector).results;
            assertEquals(
                    TestExecutionResult.Status.SUCCESSFUL,
                    results.get(idByName.get("a.Base.same")).status);
            assertEquals(
                    TestExecutionResult.Status.FAILED, results.get(idByName.get("same")).status);
        }
    }

    /** The plain name would look like the method of the subclass, which does not run. */
    @Test
    void testHiddenByAMethodThatIsNoTest_isDisplayedWithItsDeclaringClass() throws Exception {
        for (String visibility : List.of("", "private ")) {
            Class<?> sub =
                    compileHierarchy(
                            NO_ANNOTATION, "b", CONFIG + visibility, visibility, "none");
            DiscoverySelector selector = DiscoverySelectors.selectClass(sub);

            assertEquals(
                    Map.of(
                            "a.Base.same",
                            "[engine:jmc-test-engine]/[class:b.Sub]/[method:a.Base.same]"),
                    idByDisplayName(selector));
            Run run = run(selector);
            assertAllSuccessful(run);
            assertEquals(List.of("Base"), log(sub));
            assertSameAsInTheClass(sub, sub.getSuperclass().getDeclaredMethod("same"));

            Run ofSub = run(DiscoverySelectors.selectMethod(sub, sub.getDeclaredMethod("same")));
            assertEquals(List.of(), ofSub.found);
            assertEquals(Map.of(), ofSub.results);
        }
    }

    /** The bridge has the same signature, but it calls the inherited method. */
    @Test
    void inheritedTestWithABridge_hasThePlainNameAndId() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        NO_ANNOTATION,
                        "Base",
                        "class Base { " + CONFIG + "public void inherited() {} }");
        assertTrue(sample.getDeclaredMethod("inherited").isBridge(), "the sample has no bridge");
        assertEquals(
                Map.of(
                        "inherited",
                        "[engine:jmc-test-engine]/[class:samples.Sample]/[method:inherited]"),
                idByDisplayName(DiscoverySelectors.selectClass(sample)));
    }

    @Test
    void inheritedTestThatIsNotHidden_hasThePlainNameAndId() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> sample =
                    compileWithSuperclass(
                            onClass,
                            "Base",
                            "public class Base { " + CONFIG + "public void inherited() {} }",
                            CONFIG + "public void own() {}");
            String ofTheClass = "[engine:jmc-test-engine]/[class:samples.Sample]/";
            assertEquals(
                    Map.of(
                            "inherited", ofTheClass + "[method:inherited]",
                            "own", ofTheClass + "[method:own]"),
                    idByDisplayName(DiscoverySelectors.selectClass(sample)));
        }
    }

    /** A call of either method runs that of the superclass, so there is one test. */
    @Test
    void defaultMethodAndMethodOfTheSuperclass_areOneTest() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> sample =
                    compileWithSuperclass(
                            onClass,
                            "Base implements Own",
                            "public class Base {\n"
                                    + CONFIG
                                    + "public void same() { Sample.LOG.add(\"Base\"); }\n"
                                    + "}\n"
                                    + "interface Own {\n"
                                    + CONFIG
                                    + "default void same() { Sample.LOG.add(\"Own\"); }\n"
                                    + "}");

            Run run = run(DiscoverySelectors.selectClass(sample));

            assertEquals(List.of("same()"), run.found);
            assertAllSuccessful(run);
            assertEquals(List.of("new", "Base"), log(sample));
            assertSameAsInTheClass(sample, sample.getSuperclass().getDeclaredMethod("same"));
            assertSameAsInTheClass(sample, sample.getInterfaces()[0].getDeclaredMethod("same"));
        }
    }

    /** A call of the default method runs the method of the superclass, which is no test. */
    @Test
    void defaultMethodReplacedByAMethodThatIsNoTest_isNotFound() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        NO_ANNOTATION,
                        "Base implements Own",
                        "public class Base {\n"
                                + "public void same() { Sample.LOG.add(\"Base\"); }\n"
                                + "}\n"
                                + "interface Own {\n"
                                + CONFIG
                                + "default void same() { Sample.LOG.add(\"Own\"); }\n"
                                + "}",
                        CONFIG + "public void realTest() {}");
        assertNotFound(sample, sample.getSuperclass().getDeclaredMethod("same"));
        assertNotFound(sample, sample.getInterfaces()[0].getDeclaredMethod("same"));
        assertFalse(log(sample).contains("Base"), "log: " + log(sample));
    }

    /**
     * The methods return a value, so that that of the superclass is no test of an annotated class
     * either. The warning gives the interface: another one can name the method of the superclass.
     */
    @Test
    void defaultMethodReplacedByAMethodThatIsNoTest_isNamedInAWarning() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            for (String onReplacing : List.of(NO_ANNOTATION, CONFIG)) {
                Class<?> sample =
                        compileWithSuperclass(
                                onClass,
                                "Base implements Own",
                                "public class Base {\n"
                                        + onReplacing
                                        + "public int same() { return 1; }\n"
                                        + "}\n"
                                        + "interface Own {\n"
                                        + CONFIG
                                        + "default int same() { return 2; }\n"
                                        + "}",
                                CONFIG + "public void realTest() {}");
                boolean isTest = onReplacing.equals(CONFIG);

                WarningCapture capture = new WarningCapture();
                Run run = capture.around(() -> run(DiscoverySelectors.selectClass(sample)));

                assertEquals(
                        isTest ? List.of("realTest()", "same()") : List.of("realTest()"),
                        run.found);
                assertEquals(
                        !isTest, capture.names("Own.same"), "warnings: " + capture.warnings);
            }
        }
    }

    /** The private method does not replace the default method, and no call on the class runs it. */
    @Test
    void defaultMethodNextToAPrivateMethodOfTheSuperclass_hasThePlainNameAndId() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> sample =
                    compileWithSuperclass(
                            onClass,
                            "Base implements Own",
                            "public class Base {\n"
                                    + "private void same() { Sample.LOG.add(\"Base\"); }\n"
                                    + "}\n"
                                    + "interface Own {\n"
                                    + CONFIG
                                    + "default void same() { Sample.LOG.add(\"Own\"); }\n"
                                    + "}");
            DiscoverySelector selector = DiscoverySelectors.selectClass(sample);

            assertEquals(
                    Map.of("same", "[engine:jmc-test-engine]/[class:samples.Sample]/[method:same]"),
                    idByDisplayName(selector));
            WarningCapture capture = new WarningCapture();
            Run run = capture.around(() -> run(selector));
            assertAllSuccessful(run);
            assertEquals(List.of("new", "Own"), log(sample));
            assertFalse(capture.names("Own.same"), "warnings: " + capture.warnings);
            assertSameAsInTheClass(sample, sample.getInterfaces()[0].getDeclaredMethod("same"));
        }
    }

    /**
     * Other compilers than javac make such methods. A failed search would end that of all engines, so
     * the class has to fail alone.
     */
    @Test
    void testsThatDifferOnlyInTheReturnType_failWithoutStoppingOtherClasses() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            for (boolean twinsFirst : List.of(true, false)) {
                ClassLoader loader = compileTwins(onClass);
                Class<?> twins = loader.loadClass("samples.Twins");
                Class<?> other = loader.loadClass("samples.Other");
                assertEquals(
                        Set.of(int.class, String.class),
                        Arrays.stream(twins.getDeclaredMethods())
                                .filter(method -> method.getName().equals("twinA"))
                                .map(Method::getReturnType)
                                .collect(Collectors.toSet()),
                        "the sample");
                DiscoverySelector ofTwins = DiscoverySelectors.selectClass(twins);
                DiscoverySelector ofOther = DiscoverySelectors.selectClass(other);

                List<String> failures =
                        twinsFirst ? failures(ofTwins, ofOther) : failures(ofOther, ofTwins);

                assertEquals(List.of("other"), log(other), "failures: " + failures);
                assertTrue(
                        failures.stream().anyMatch(JmcTestDiscoveryTest::namesBothTwins),
                        "no failure that names both methods: " + failures);
            }
        }
    }

    private static boolean namesBothTwins(String failure) {
        return failure.contains("twinA")
                && Pattern.compile("\\bint\\b").matcher(failure).find()
                && Pattern.compile("\\bString\\b").matcher(failure).find();
    }

    /** Compiles two methods of two names and gives the second one the name of the first. */
    private ClassLoader compileTwins(String onClass) throws Exception {
        String twins =
                onClass
                        + "public class Twins {\n"
                        + CHECK
                        + "public int twinA(List<String> list) { return 1; }\n"
                        + CHECK
                        + "public String twinB(List<String> list) { return null; }\n"
                        + "}\n";
        String other =
                "public class Other {\n"
                        + "public static final List<String> LOG = new ArrayList<>();\n"
                        + CONFIG
                        + "public void other() { LOG.add(\"other\"); }\n"
                        + "}\n";
        ClassLoader loader =
                compileFiles(
                        Map.of(
                                "Twins", "package samples;\n" + IMPORTS + twins,
                                "Other", "package samples;\n" + IMPORTS + other));
        Path file = Path.of(loader.getResource("samples/Twins.class").toURI());
        String bytes = Files.readString(file, StandardCharsets.ISO_8859_1);
        Files.writeString(file, bytes.replace("twinB", "twinA"), StandardCharsets.ISO_8859_1);
        return loader;
    }

    /** Two loaders give two classes of one name, whose tests have the same ids. */
    @Test
    void testsOfTwoClassesOfOneName_areRefused() throws Exception {
        for (String onClass : List.of(CONFIG, NO_ANNOTATION)) {
            Class<?> one = compile(onClass, CONFIG + "public void first() {}");
            try (URLClassLoader loader =
                    new URLClassLoader(samples.getURLs(), getClass().getClassLoader())) {
                Class<?> other = loader.loadClass(one.getName());
                assertNotEquals(one, other);
                assertRefused(
                        one.getName(),
                        DiscoverySelectors.selectClass(one),
                        DiscoverySelectors.selectClass(other));
                assertRefused(
                        one.getName(),
                        DiscoverySelectors.selectMethod(one, one.getMethod("first")),
                        DiscoverySelectors.selectMethod(other, other.getMethod("first")));
            }
        }
    }

    private static void assertRefused(String name, DiscoverySelector... selectors) {
        List<String> failures = failures(selectors);
        assertTrue(
                failures.stream().anyMatch(failure -> failure.contains(name)),
                "no failure that names the class: " + failures);
    }

    private static Map<String, String> idByDisplayName(DiscoverySelector selector) {
        TestPlan plan = discover(launcher(), selector);
        Map<String, String> ids = new TreeMap<>();
        plan.getRoots().stream()
                .flatMap(root -> plan.getDescendants(root).stream())
                .filter(test -> test.getSource().orElse(null) instanceof MethodSource)
                .forEach(
                        test ->
                                assertNull(
                                        ids.put(test.getDisplayName(), test.getUniqueId()),
                                        "two tests with the name " + test.getDisplayName()));
        return ids;
    }

    /**
     * Neither method overrides the other. Both are tests of the subclass: they are run and reported
     * with ids of their own, and a violation in either one shows.
     */
    private void assertBothReported(
            String onClass, String onMethod, String packageOfSub, String visibility)
            throws Exception {
        for (String violator : List.of("none", "Base", "Sub")) {
            Class<?> sub = compileSubclass(onClass, onMethod, packageOfSub, visibility, violator);
            DiscoverySelector ofTheClass = DiscoverySelectors.selectClass(sub);

            Run run = run(ofTheClass);

            assertEquals(List.of("same()", "same()"), run.found);
            assertEquals(2, run.results.size(), "results: " + run.results);
            assertEquals(List.of("Base", "Sub"), log(sub).stream().sorted().toList());
            List<String> failed =
                    run.results.values().stream()
                            .filter(r -> r.status != TestExecutionResult.Status.SUCCESSFUL)
                            .map(Result::message)
                            .toList();
            assertEquals(violator.equals("none") ? 0 : 1, failed.size(), "failed: " + failed);
            for (String message : failed) {
                assertTrue(message.contains("violation in " + violator), message);
            }

            // each method alone, and the two together, give the answer of the class
            DiscoverySelector ofBase =
                    DiscoverySelectors.selectMethod(
                            sub, sub.getSuperclass().getDeclaredMethod("same"));
            DiscoverySelector ofSub =
                    DiscoverySelectors.selectMethod(sub, sub.getDeclaredMethod("same"));
            Map<String, Result> alone = new TreeMap<>();
            for (DiscoverySelector selector : List.of(ofBase, ofSub)) {
                Run one = run(selector);
                assertEquals(1, one.results.size(), selector + ": " + one.results);
                alone.putAll(one.results);
            }
            assertEquals(run.results, alone);
            assertEquals(run.results, run(ofBase, ofSub).results);
            assertEquals(run.results, run(ofTheClass, ofBase, ofSub).results);

            // a name alone means the method of the subclass; the engine may add the other
            Map<String, Result> byName =
                    run(DiscoverySelectors.selectMethod(sub, "same")).results;
            assertTrue(
                    byName.entrySet().containsAll(run(ofSub).results.entrySet()),
                    "by name: " + byName);
            assertTrue(
                    run.results.entrySet().containsAll(byName.entrySet()), "by name: " + byName);
        }
    }

    /** {@code a.Base} and a subclass {@code Sub}, each with a method {@code same()}. */
    private Class<?> compileSubclass(
            String onClass,
            String onMethod,
            String packageOfSub,
            String visibility,
            String violator)
            throws Exception {
        String modifiers = onMethod + visibility;
        return compileHierarchy(onClass, packageOfSub, modifiers, modifiers, violator);
    }

    private Class<?> compileHierarchy(
            String onClass,
            String packageOfSub,
            String modifiersInBase,
            String modifiersInSub,
            String violator)
            throws Exception {
        String base =
                "public class Base {\n"
                        + "    public static final List<String> LOG =\n"
                        + "            Collections.synchronizedList(new ArrayList<>());\n"
                        + sameMethod("Base", modifiersInBase, violator)
                        + "}\n";
        String sub =
                onClass
                        + "public class Sub extends a.Base {\n"
                        + sameMethod("Sub", modifiersInSub, violator)
                        + "}\n";
        return compileFiles(
                        Map.of(
                                "Base", "package a;\n" + IMPORTS + base,
                                "Sub", "package " + packageOfSub + ";\n" + IMPORTS + sub))
                .loadClass(packageOfSub + ".Sub");
    }

    private static String sameMethod(String name, String modifiers, String violator) {
        String violation =
                name.equals(violator)
                        ? " throw new AssertionError(\"violation in " + name + "\");"
                        : "";
        return "    " + modifiers + "void same() { LOG.add(\"" + name + "\");" + violation + " }\n";
    }

    // Configuration of an inherited method

    @Test
    void methodInheritedFromAbstractClass_runsOnTheSelectedClassWithItsConfiguration()
            throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        "@JmcCheckConfiguration(numIterations = 5) ",
                        "Base",
                        "public abstract class Base {\n"
                                + "    public void inherited() { hook(); }\n"
                                + "    protected abstract int hook();\n"
                                + "}",
                        "@Override protected int hook() {",
                        "    LOG.add(\"hook of \" + getClass().getSimpleName());",
                        "    return 0;",
                        "}");

        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(List.of("inherited()"), run.found);
        assertAllSuccessful(run);
        assertEquals(5, Collections.frequency(log(sample), "hook of Sample"), "iterations");
        assertEquals(5, Collections.frequency(log(sample), "new"), "objects");
        assertSameAsInTheClass(sample, sample.getMethod("inherited"));
    }

    @Test
    void inheritedMethodWithItsOwnConfiguration_keepsIt() throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        "@JmcCheckConfiguration(numIterations = 5) ",
                        "Base",
                        "public class Base {\n"
                                + "    @JmcCheckConfiguration(numIterations = 3)\n"
                                + "    public void inherited() {}\n"
                                + "}");

        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(List.of("inherited()"), run.found);
        assertAllSuccessful(run);
        assertEquals(List.of("new", "new", "new"), log(sample));
    }

    @Test
    void trustOfTheSuperclass_isUsedForAClassWithoutAnnotation() throws Exception {
        assertStrategy(NO_ANNOTATION, TRUST, "TrustStrategy", TRUST_EXECUTIONS);
    }

    @Test
    void trustOfTheSuperclass_isUsedIfTheConfigurationNamesNoStrategy() throws Exception {
        assertStrategy(
                "@JmcCheckConfiguration(numIterations = 7) ",
                TRUST,
                "TrustStrategy",
                TRUST_EXECUTIONS);
    }

    @Test
    void trustOfTheSuperclass_isNotUsedIfTheConfigurationNamesAnotherStrategy() throws Exception {
        assertStrategy(
                "@JmcCheckConfiguration(numIterations = 7, strategy = \"pct\") ",
                TRUST,
                "PCTSchedulingStrategy",
                7);
    }

    @Test
    void trustOfTheSelectedClass_isUsedAlsoIfTheConfigurationNamesAnotherStrategy()
            throws Exception {
        assertStrategy(
                "@JmcCheckConfiguration(numIterations = 7, strategy = \"pct\") " + TRUST,
                NO_ANNOTATION,
                "TrustStrategy",
                TRUST_EXECUTIONS);
    }

    /**
     * Runs an inherited method that has {@code @JmcCheck} and no configuration. The main thread writes
     * a field while another thread reads it, so trust has two executions: the read takes the first
     * value or the second. The object of the field is a constant, because its hash code has to be the
     * same in each execution and the sample is not instrumented. The other strategies run as often as
     * the configuration says. The time limit is there because without a configuration there is no
     * number of iterations.
     */
    private void assertStrategy(
            String onClass, String onSuperclass, String strategy, int executions) throws Exception {
        Class<?> sample =
                compileWithSuperclass(
                        onClass,
                        "Base",
                        String.join(
                                "\n",
                                "import org.mpi_sws.jmc.api.util.concurrent.JmcThread;",
                                "import org.mpi_sws.jmc.runtime.*;",
                                onSuperclass,
                                "public class Base {",
                                "    @JmcCheck @JmcTimeout(20)",
                                "    @JmcExpectExecutions(" + executions + ")",
                                "    public void inherited() throws Exception {",
                                "        note(JmcRuntime.strategy().getClass().getSimpleName());",
                                "        write(0);",
                                "        JmcThread reader = new JmcThread(() ->",
                                "            JmcRuntimeUtils.readEvent(\"samples/Base\", \"x\", \"I\", \"cell\"));",
                                "        reader.start();",
                                "        write(1);",
                                "        reader.join1();",
                                "    }",
                                "    private void write(int value) {",
                                "        JmcRuntimeUtils.writeEvent(value, \"samples/Base\", \"x\", \"I\", \"cell\");",
                                "    }",
                                "    protected int note(String strategy) { return 0; }",
                                "}"),
                        "@Override protected int note(String strategy) {",
                        "    LOG.add(strategy);",
                        "    return 0;",
                        "}");

        Run run = run(DiscoverySelectors.selectClass(sample));

        assertEquals(List.of("inherited()"), run.found);
        assertAllSuccessful(run);
        assertEquals(
                Set.of("new", strategy), Set.copyOf(log(sample)), "the strategy of each iteration");
    }

    /** Compares the results as a whole, so that a failure shows its message. */
    private static void assertAllSuccessful(Run run) {
        List<Result> expected =
                run.found.stream()
                        .map(m -> new Result(m, TestExecutionResult.Status.SUCCESSFUL, null))
                        .toList();
        assertEquals(expected, List.copyOf(run.results.values()));
    }

    // Running the engine

    /** What the engine reports for one test; the message includes those of the causes. */
    private record Result(String method, TestExecutionResult.Status status, String message) {}

    /** The methods found, sorted and with repetitions, and the results by the id of the test. */
    private record Run(List<String> found, Map<String, Result> results) {

        Map<String, Result> of(Method method) {
            Map<String, Result> of = new TreeMap<>(results);
            of.values().removeIf(result -> !signature(method).equals(result.method));
            return of;
        }

        Map<String, TestExecutionResult.Status> resultsByMethod() {
            Map<String, TestExecutionResult.Status> byMethod = new TreeMap<>();
            results.values().forEach(result -> byMethod.put(result.method, result.status));
            return byMethod;
        }
    }

    private static Map<String, TestExecutionResult.Status> allSuccessful(List<String> methods) {
        Map<String, TestExecutionResult.Status> expected = new TreeMap<>();
        methods.forEach(method -> expected.put(method, TestExecutionResult.Status.SUCCESSFUL));
        return expected;
    }

    private static Launcher launcher() {
        return LauncherFactory.create(
                LauncherConfig.builder()
                        .enableTestEngineAutoRegistration(false)
                        .enableTestExecutionListenerAutoRegistration(false)
                        .enableLauncherSessionListenerAutoRegistration(false)
                        .enableLauncherDiscoveryListenerAutoRegistration(false)
                        .enablePostDiscoveryFilterAutoRegistration(false)
                        .addTestEngines(new JmcTestEngine())
                        .build());
    }

    private static TestPlan discover(Launcher launcher, DiscoverySelector... selectors) {
        return launcher.discover(
                LauncherDiscoveryRequestBuilder.request().selectors(selectors).build());
    }

    private static Run run(DiscoverySelector... selectors) {
        ThrowingSupplier<Run> run = () -> runWithoutLimit(selectors);
        return assertTimeoutPreemptively(LIMIT, run);
    }

    private static Run runWithoutLimit(DiscoverySelector... selectors) {
        Launcher launcher = launcher();
        TestPlan plan = discover(launcher, selectors);
        List<String> found = found(plan);
        Map<String, Result> results = new TreeMap<>();
        List<String> problems = new ArrayList<>();
        launcher.execute(
                plan,
                new TestExecutionListener() {
                    @Override
                    public void executionFinished(TestIdentifier test, TestExecutionResult result) {
                        String message =
                                result.getThrowable()
                                        .map(thrown -> messagesOf(thrown))
                                        .orElse(null);
                        if (test.isTest()) {
                            Result one = new Result(methodOf(test), result.getStatus(), message);
                            if (results.put(test.getUniqueId(), one) != null) {
                                problems.add("two results for " + test.getUniqueId());
                            }
                        } else if (result.getStatus() != TestExecutionResult.Status.SUCCESSFUL) {
                            problems.add(test.getUniqueId() + ": " + result);
                        }
                    }
                });
        assertEquals(List.of(), problems);
        return new Run(found, results);
    }

    /** The messages of everything that fails, the search for tests included, each with its causes. */
    private static List<String> failures(DiscoverySelector... selectors) {
        List<String> failures = Collections.synchronizedList(new ArrayList<>());
        Launcher launcher = launcher();
        TestPlan plan;
        try {
            plan = discover(launcher, selectors);
        } catch (JUnitException e) {
            return List.of(messagesOf(e));
        }
        TestExecutionListener listener =
                new TestExecutionListener() {
                    @Override
                    public void executionFinished(TestIdentifier test, TestExecutionResult result) {
                        if (result.getStatus() == TestExecutionResult.Status.SUCCESSFUL) {
                            return;
                        }
                        failures.add(messagesOf(result.getThrowable().orElse(null)));
                    }
                };
        assertTimeoutPreemptively(LIMIT, () -> launcher.execute(plan, listener));
        return failures;
    }

    /** The messages of a failure and its causes: what a test method throws is a cause. */
    private static String messagesOf(Throwable thrown) {
        StringBuilder text = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            text.append(t.getMessage()).append("; ");
        }
        return text.toString();
    }

    /** Collects what is logged as a warning or worse, by any class. */
    private static final class WarningCapture extends AbstractAppender {

        private final List<String> warnings = Collections.synchronizedList(new ArrayList<>());

        WarningCapture() {
            super("discovery-warnings", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            if (event.getLevel().isMoreSpecificThan(Level.WARN)) {
                warnings.add(event.getMessage().getFormattedMessage());
            }
        }

        <T> T around(Supplier<T> action) {
            Logger root = (Logger) LogManager.getRootLogger();
            start();
            root.addAppender(this);
            try {
                return action.get();
            } finally {
                root.removeAppender(this);
                stop();
            }
        }

        boolean names(String method) {
            return warnings.stream().anyMatch(warning -> warning.contains(method));
        }
    }

    private static List<String> found(TestPlan plan) {
        return plan.getRoots().stream()
                .flatMap(root -> plan.getDescendants(root).stream())
                .filter(test -> test.getSource().orElse(null) instanceof MethodSource)
                .map(JmcTestDiscoveryTest::methodOf)
                .sorted()
                .toList();
    }

    /** The signature of the method of a test, or {@code null} if the test is not a method. */
    private static String methodOf(TestIdentifier test) {
        return test.getSource().orElse(null) instanceof MethodSource source
                ? signature(source.getJavaMethod())
                : null;
    }

    private static String signature(Method method) {
        return method.getName()
                + Stream.of(method.getParameterTypes())
                        .map(Class::getName)
                        .collect(Collectors.joining(", ", "(", ")"));
    }

    // Sample classes

    /** What the constructor and the methods of a sample class have noted; reading it runs neither. */
    @SuppressWarnings("unchecked")
    private static List<String> log(Class<?> sample) throws ReflectiveOperationException {
        return List.copyOf((List<String>) sample.getField("LOG").get(null));
    }

    /** Compiles and loads a public class; its constructor and its methods can add to its LOG. */
    private Class<?> compile(String onClass, String... methods) throws Exception {
        return compileWithSuperclass(onClass, "Object", "", methods);
    }

    /** The source of the superclass, if it is not Object, is that of a class {@code Base}. */
    private Class<?> compileWithSuperclass(
            String onClass, String superclass, String superclassSource, String... methods)
            throws Exception {
        String sample =
                String.join(
                        "\n",
                        "package samples;",
                        IMPORTS,
                        onClass,
                        "public class Sample extends " + superclass + " {",
                        "public static final List<String> LOG =",
                        "        Collections.synchronizedList(new ArrayList<>());",
                        "public Sample() { LOG.add(\"new\"); }",
                        String.join("\n", methods),
                        "}",
                        "");
        String base = "package samples;\n" + IMPORTS + superclassSource + "\n";
        return compileFiles(Map.of("Sample", sample, "Base", base)).loadClass("samples.Sample");
    }

    /** Compiles files, given by the name of their class, and returns a loader of the classes. */
    private ClassLoader compileFiles(Map<String, String> sources) throws Exception {
        closeSamples();
        Path root = Files.createTempDirectory(dir, "samples");
        String libraries =
                placeOf(JmcCheckConfiguration.class) + File.pathSeparator + placeOf(Test.class);
        Path classes = Files.createDirectory(root.resolve("classes"));
        List<String> arguments =
                new ArrayList<>(
                        List.of(
                                "-proc:none",
                                "-classpath",
                                libraries,
                                "-d",
                                classes.toString()));
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path file = root.resolve(source.getKey() + ".java");
            Files.writeString(file, source.getValue());
            arguments.add(file.toString());
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertNotNull(javac, "the tests need a JDK");
        int exit = javac.run(null, null, null, arguments.toArray(new String[0]));
        assertEquals(0, exit, "javac of the sample");
        samples =
                new URLClassLoader(
                        new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
        return samples;
    }

    private static Path placeOf(Class<?> c) throws Exception {
        return Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}
