package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.IllegalClassFormatException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/** Shared transformer calls and javac compilation for the tests of managed static initialization. */
final class ManagedStaticsSupport {

    /** Agent scope used by these tests. */
    static final String SCOPE = "instrumentingPackages=org.mpi_sws.jmcagentfixtures";

    /** Directory of the javac fixtures' sources, relative to the agent project. */
    static final String FIXTURE_SOURCES = "src/test/java/org/mpi_sws/jmcagentfixtures/statics";

    /** Binary-name prefix of the javac fixtures. */
    static final String FIXTURE_PKG = "org.mpi_sws.jmcagentfixtures.statics.";

    /** Not instantiable. */
    private ManagedStaticsSupport() {}

    /**
     * Transforms with a fresh transformer built from the given agent arguments, the test class
     * loader as defining loader, and checks that no class was recorded as not instrumented. The
     * record lasts for the life of the JVM and another test may have made one, so it is compared
     * with what it was before the call; a failure in a JVM with a record is seen by what the
     * transformer throws.
     *
     * @param agentArgs the agent arguments
     * @param binaryName the class's binary name
     * @param in the class file
     * @return the output (the input if the transformer returned {@code null})
     */
    static byte[] transform(String agentArgs, String binaryName, byte[] in) {
        PremainInstrumentor pi = new PremainInstrumentor(new AgentArgs(agentArgs));
        String before = JmcRefusal.notInstrumented();
        byte[] out;
        try {
            out = pi.transform(
                    ManagedStaticsSupport.class.getClassLoader(),
                    binaryName.replace('.', '/'),
                    null,
                    null,
                    in.clone());
        } catch (IllegalClassFormatException e) {
            throw new AssertionError(binaryName + " could not be instrumented", e);
        }
        assertEquals(before, JmcRefusal.notInstrumented(),
                "recorded as not instrumented while transforming " + binaryName);
        return out == null ? in : out;
    }

    /**
     * Reads the class file of a class on the test class path, as the compiler wrote it.
     *
     * @param binaryName the binary name
     * @return the class file
     * @throws IOException if it cannot be read
     */
    static byte[] classFile(String binaryName) throws IOException {
        String path = binaryName.replace('.', '/') + ".class";
        ClassLoader loader = ManagedStaticsSupport.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("no class file for " + binaryName);
            }
            return in.readAllBytes();
        }
    }

    /**
     * Transforms with the option on.
     *
     * @param binaryName the binary name
     * @param in the class file
     * @return the output
     */
    static byte[] on(String binaryName, byte[] in) {
        return transform(SCOPE + ",jmcManagedStatics=on", binaryName, in);
    }

    /**
     * Transforms with the option omitted.
     *
     * @param binaryName the binary name
     * @param in the class file
     * @return the output
     */
    static byte[] off(String binaryName, byte[] in) {
        return transform(SCOPE, binaryName, in);
    }

    /** Compiled javac fixtures, by debug flag. */
    private static final Map<String, Map<String, byte[]>> COMPILED = new HashMap<>();

    /**
     * Compiles every fixture source with javac and the given debug flag.
     *
     * @param debugFlag {@code -g} or {@code -g:none}
     * @return class files by binary name
     * @throws Exception if compilation fails
     */
    static Map<String, byte[]> javac(String debugFlag) throws Exception {
        return javac(debugFlag, FIXTURE_SOURCES);
    }

    /**
     * Compiles every source directly in a directory with javac and the given debug flag.
     *
     * @param debugFlag {@code -g} or {@code -g:none}
     * @param sourceDir the directory, relative to the agent project
     * @return class files by binary name
     * @throws Exception if compilation fails
     */
    static synchronized Map<String, byte[]> javac(String debugFlag, String sourceDir) throws Exception {
        String cacheKey = debugFlag + " " + sourceDir;
        Map<String, byte[]> cached = COMPILED.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        Path srcDir = Paths.get(sourceDir);
        List<String> sources;
        try (Stream<Path> s = Files.list(srcDir)) {
            sources = s.filter(p -> p.toString().endsWith(".java")).map(Path::toString).collect(Collectors.toList());
        }
        Path out = Files.createTempDirectory("jmc-statics-javac");
        List<String> args = new ArrayList<>(Arrays.asList(
                debugFlag, "--release", "17", "-proc:none", "-nowarn", "-d", out.toString(),
                "-cp", System.getProperty("java.class.path")));
        args.addAll(sources);
        int rc = compiler.run(null, null, null, args.toArray(new String[0]));
        if (rc != 0) {
            throw new IllegalStateException("javac " + debugFlag + " failed: " + rc);
        }
        Map<String, byte[]> classes = new HashMap<>();
        try (Stream<Path> walk = Files.walk(out)) {
            for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".class"))::iterator) {
                String rel = out.relativize(p).toString().replace(File.separatorChar, '/');
                classes.put(rel.substring(0, rel.length() - 6).replace('/', '.'), Files.readAllBytes(p));
            }
        }
        COMPILED.put(cacheKey, classes);
        return classes;
    }

    /**
     * One javac fixture class file.
     *
     * @param debugFlag the debug flag
     * @param simpleBinary the binary name below the fixture package, e.g. {@code Shapes$Executor}
     * @return the class file
     * @throws Exception if compilation fails or the class is missing
     */
    static byte[] fixture(String debugFlag, String simpleBinary) throws Exception {
        byte[] b = javac(debugFlag).get(FIXTURE_PKG + simpleBinary);
        if (b == null) {
            throw new IllegalStateException("no class " + simpleBinary + " in " + javac(debugFlag).keySet());
        }
        return b;
    }
}
