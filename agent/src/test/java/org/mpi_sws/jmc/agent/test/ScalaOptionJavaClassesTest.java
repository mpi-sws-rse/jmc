package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.mpi_sws.jmc.agent.visitors.JmcVisitor;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/**
 * The option {@code scalaLibrary} changes nothing for classes that are not of the Scala library: the
 * output of the agent is the same with the option absent, true and false, whatever the option {@code
 * jmcManagedStatics} is.
 *
 * <p>The classes are those of these tests, of the module core, and of the library ASM.
 */
class ScalaOptionJavaClassesTest {

    /** The agent never instruments its own package, so the tests in it get another name. */
    private static final String OWN = "org/mpi_sws/jmc/agent/";

    /** As long as {@link #OWN}, so that a class file stays one when the name is replaced in it. */
    private static final String RENAMED = "org/mpi_sws/jmc/other/";

    /** One line for each transformed class would be too many. */
    @BeforeEach
    void logLess() {
        Configurator.setLevel(PremainInstrumentor.class.getName(), Level.WARN);
    }

    @AfterEach
    void logAsBefore() {
        Configurator.setLevel(PremainInstrumentor.class.getName(), Level.INFO);
    }

    private static byte[] renamed(byte[] file) {
        // Every byte is one character, and the names have only ASCII characters.
        String text = new String(file, StandardCharsets.ISO_8859_1);
        return text.replace(OWN, RENAMED).getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Adds the class files of the directory or the jar that {@code witness} is in. */
    private static void addClassFiles(Class<?> witness, Map<String, byte[]> files)
            throws Exception {
        Path root =
                Path.of(witness.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (Files.isDirectory(root)) {
            List<Path> paths;
            try (Stream<Path> walk = Files.walk(root)) {
                paths = walk.filter(Files::isRegularFile).toList();
            }
            for (Path path : paths) {
                add(root.relativize(path).toString().replace('\\', '/'), Files.readAllBytes(path), files);
            }
        } else {
            try (JarFile jar = new JarFile(root.toFile())) {
                for (JarEntry entry : Collections.list(jar.entries())) {
                    try (InputStream in = jar.getInputStream(entry)) {
                        add(entry.getName(), in.readAllBytes(), files);
                    }
                }
            }
        }
    }

    private static void add(String path, byte[] file, Map<String, byte[]> files) {
        if (path.endsWith(".class")
                && !path.startsWith("META-INF/")
                && !path.endsWith("module-info.class")) {
            byte[] renamed = renamed(file);
            files.put(new ClassReader(renamed).getClassName(), renamed);
        }
    }

    /** Finds the class files under their new names, and never a class. */
    private static ClassLoader loaderOf(Map<String, byte[]> files) {
        return new ClassLoader(ScalaOptionJavaClassesTest.class.getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                byte[] file = files.get(name.replaceFirst("\\.class$", ""));
                return file == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(file);
            }
        };
    }

    private static byte[] transform(
            String options, ClassLoader loader, Map.Entry<String, byte[]> file) throws Exception {
        return new PremainInstrumentor(new AgentArgs(options))
                .transform(loader, file.getKey(), null, null, file.getValue());
    }

    /** A failure in the agent is kept for the whole JVM, so it is looked for without the agent. */
    private static boolean canBeInstrumented(
            ClassLoader loader, byte[] file, boolean readValues, boolean managedStatics) {
        try {
            JmcVisitor.transform(
                    file,
                    InstrumentationLevel.FULL,
                    readValues,
                    managedStatics,
                    loader,
                    name -> true,
                    name -> null);
            return true;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    @Test
    void theOutputDoesNotDependOnTheOption() throws Exception {
        Map<String, byte[]> files = new TreeMap<>();
        addClassFiles(ScalaOptionJavaClassesTest.class, files);
        addClassFiles(JmcRefusal.class, files);
        addClassFiles(ClassReader.class, files);
        addClassFiles(ClassNode.class, files);
        ClassLoader loader = loaderOf(files);
        int instrumented = 0;
        int changedByStatics = 0;
        List<String> leftOut = new ArrayList<>();
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            if (!canBeInstrumented(loader, file.getValue(), false, false)
                    || !canBeInstrumented(loader, file.getValue(), true, false)
                    || !canBeInstrumented(loader, file.getValue(), false, true)
                    || !canBeInstrumented(loader, file.getValue(), true, true)) {
                leftOut.add(file.getKey());
                continue;
            }
            for (String options :
                    new String[] {"debug=false", "instrumentingPackages=org.mpi_sws,readValues=true"}) {
                byte[] absent = transform(options, loader, file);
                for (String statics :
                        new String[] {"", ",jmcManagedStatics=off", ",jmcManagedStatics=on"}) {
                    String both = options + statics;
                    byte[] withoutLibrary = transform(both, loader, file);
                    for (boolean value : new boolean[] {true, false}) {
                        assertArrayEquals(
                                withoutLibrary,
                                transform(both + ",scalaLibrary=" + value, loader, file),
                                file.getKey() + " with " + both + " and scalaLibrary=" + value);
                    }
                    if (!statics.endsWith("=on")) {
                        assertArrayEquals(absent, withoutLibrary, file.getKey() + " with " + both);
                    } else if (!Arrays.equals(absent, withoutLibrary)) {
                        changedByStatics++;
                    }
                }
                if (!Arrays.equals(absent, file.getValue())) {
                    instrumented++;
                }
            }
        }
        System.out.println(
                files.size() + " class files, " + instrumented + " outputs differ from the input,"
                        + " left out: " + leftOut);
        assertTrue(instrumented > 200, "too few classes were instrumented: " + instrumented);
        assertTrue(changedByStatics > 0, "the option jmcManagedStatics changed no class");
        assertTrue(leftOut.size() * 20 < files.size(), "too many were left out: " + leftOut);
    }
}
