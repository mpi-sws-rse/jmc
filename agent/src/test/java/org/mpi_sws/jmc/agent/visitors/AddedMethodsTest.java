package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.api.JmcObject;
import org.mpi_sws.jmc.integrations.junit5.engine.JmcTestEngine;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * The methods that the agent adds to a class: they are marked synthetic, the code that calls them by
 * reflection finds them, and the test engine does not take them for tests.
 *
 * <p>The sample classes are source text that is compiled into a temporary directory, so no run of the
 * tests of the build finds them.
 */
class AddedMethodsTest {

    @TempDir Path dir;

    /** Defines classes from their bytes. */
    private static final class Definer extends ClassLoader {
        Definer() {
            super(AddedMethodsTest.class.getClassLoader());
        }

        Class<?> define(byte[] file) {
            return defineClass(null, file, 0, file.length);
        }
    }

    @Test
    void theAddedMethodsAreSynthetic() throws Exception {
        Class<?> identity = identity();
        assertTrue(identity.getMethod("jmcHashCode").isSynthetic(), "jmcHashCode");
        assertTrue(identity.getMethod("jmcToString").isSynthetic(), "jmcToString");
        assertTrue(identity.getMethod("jmcEquals", Object.class).isSynthetic(), "jmcEquals");
        // the program's own methods stay as they are
        assertFalse(identity.getDeclaredMethod("hashCode").isSynthetic(), "hashCode");
        assertFalse(identity.getDeclaredMethod("toString").isSynthetic(), "toString");
        assertFalse(
                identity.getDeclaredMethod("equals", Object.class).isSynthetic(), "equals");
    }

    /** The whole pipeline leaves a class with a finalizer as it is, so this uses the one visitor. */
    @Test
    void theRenamedFinalizerIsSynthetic() throws Exception {
        byte[] file =
                compile(
                        "Finalized",
                        "public class Finalized { @Override protected void finalize() {} }");
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        new ClassReader(file).accept(new JmcNativeMethodVisitor(writer), 0);
        ClassNode result = new ClassNode();
        new ClassReader(writer.toByteArray()).accept(result, 0);

        List<MethodNode> renamed =
                result.methods.stream().filter(m -> m.name.equals("jmcFinalize")).toList();
        assertEquals(1, renamed.size());
        assertNotEquals(0, renamed.get(0).access & Opcodes.ACC_SYNTHETIC, "jmcFinalize");
        assertTrue(result.methods.stream().noneMatch(m -> m.name.equals("finalize")));
    }

    /**
     * The methods of the sample and those of its superclass give different answers. The added methods
     * use the superclass, and without them the lookups would use the sample's own methods.
     */
    @Test
    void theLookupsFindTheAddedMethods() throws Exception {
        Class<?> identity = identity();
        Object one = identity.getConstructor().newInstance();
        Object other = identity.getConstructor().newInstance();
        assertEquals(42, one.hashCode());
        assertEquals(one, other);

        assertEquals(7, JmcObject.handleHashCode(one));
        assertFalse(JmcObject.handleEquals(one, other));
        assertFalse(identity.getField("viaToString").getBoolean(null));
        assertEquals("samples.Identity@7", JmcObject.handleToString(one));
        assertTrue(
                identity.getField("viaToString").getBoolean(null), "jmcToString was not called");
    }

    @Test
    void theAddedMethodsAreNotFoundAsTests() throws Exception {
        assertSameTests(
                List.of("helper", "realTest"),
                String.join(
                        "\n",
                        "@JmcCheckConfiguration(numIterations = 1)",
                        "public class Checked {",
                        "    private static int count = Integer.parseInt(\"1\");",
                        "    public void realTest() { count++; }",
                        "    public void helper() {}",
                        "    @Override public String toString() { return \"own\"; }",
                        "}"));
    }

    /** The agent moves the body of a synchronized method to a second method. */
    @Test
    void theCopyOfASynchronizedMethodIsNotFoundAsATest() throws Exception {
        assertSameTests(
                List.of("synchronizedTest"),
                String.join(
                        "\n",
                        "@JmcCheckConfiguration(numIterations = 1)",
                        "public class Checked {",
                        "    public synchronized void synchronizedTest() {}",
                        "}"));
    }

    /** The engine finds the same tests in the class with and without the agent's changes. */
    private void assertSameTests(List<String> expected, String source) throws Exception {
        byte[] file = compile("Checked", source);
        Class<?> plain = new Definer().define(file);
        Class<?> transformed = new Definer().define(JmcVisitor.transform(file));
        assertTrue(
                Arrays.stream(transformed.getDeclaredMethods())
                        .anyMatch(m -> m.getName().equals("jmcHashCode")),
                "the agent did not change the class");
        assertEquals(expected, testsOf(plain));
        assertEquals(expected, testsOf(transformed));
    }

    private static List<String> testsOf(Class<?> sample) {
        return new JmcTestEngine()
                .discover(
                        LauncherDiscoveryRequestBuilder.request()
                                .selectors(DiscoverySelectors.selectClass(sample))
                                .build(),
                        UniqueId.forEngine("jmc-test-engine"))
                .getDescendants().stream()
                .map(test -> test.getSource().orElse(null))
                .filter(MethodSource.class::isInstance)
                .map(source -> ((MethodSource) source).getMethodName())
                .sorted()
                .collect(Collectors.toList());
    }

    /** A class changed by the agent, with a superclass that is not. */
    private Class<?> identity() throws Exception {
        Definer loader = new Definer();
        loader.define(
                compile(
                        "Probe",
                        String.join(
                                "\n",
                                "public class Probe {",
                                "    public static boolean viaToString;",
                                "    @Override public int hashCode() {",
                                "        for (StackTraceElement e : new Throwable().getStackTrace()) {",
                                "            viaToString |= e.getMethodName().equals(\"jmcToString\");",
                                "        }",
                                "        return 7;",
                                "    }",
                                "    @Override public boolean equals(Object o) { return false; }",
                                "}")));
        return loader.define(
                JmcVisitor.transform(
                        compile(
                                "Identity",
                                String.join(
                                        "\n",
                                        "public class Identity extends Probe {",
                                        "    @Override public int hashCode() { return 42; }",
                                        "    @Override public boolean equals(Object o) { return true; }",
                                        "    @Override public String toString() { return \"own\"; }",
                                        "}"))));
    }

    /** Compiles a class of the package {@code samples}, which can use those compiled before it. */
    private byte[] compile(String name, String source) throws Exception {
        Path file = dir.resolve(name + ".java");
        Files.writeString(
                file,
                "package samples;\nimport org.mpi_sws.jmc.annotations.*;\n" + source + "\n");
        Path jmc =
                Path.of(
                        JmcCheckConfiguration.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        Path classes = Files.createDirectories(dir.resolve("classes"));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertNotNull(javac, "the tests need a JDK");
        int exit =
                javac.run(
                        null,
                        null,
                        null,
                        "-proc:none",
                        "-classpath",
                        jmc + System.getProperty("path.separator") + classes,
                        "-d",
                        classes.toString(),
                        file.toString());
        assertEquals(0, exit, "javac of the sample");
        return Files.readAllBytes(classes.resolve("samples").resolve(name + ".class"));
    }
}
