package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Not a test: two tools that regenerate the pinned reference lists from a reference agent, written
 * as JUnit methods so that they run with the test class path. Each is off unless its own variable is
 * set, so setting {@code JMC_STATICINIT_REF_AGENT_JAR} for {@link OffModeReferenceIdentityTest}
 * runs neither:
 *
 * <ul>
 *   <li>{@link #pinnedListFromReferenceAgent} needs {@code JMC_STATICINIT_PINNED_LIST_TOOL} (any
 *       value) and {@code JMC_STATICINIT_REF_AGENT_JAR};
 *   <li>{@link #channelReferencesFromReferenceTree} needs {@code JMC_STATICINIT_REF_CLASSES} and
 *       {@code JMC_STATICINIT_REF_AGENT_JAR}.
 * </ul>
 *
 * <p>Each writes its lists under this module's {@code build/} directory and asserts only that they
 * were produced. Binary names starting with a prefix in {@code JMC_STATICINIT_CORPUS_EXCLUDE} are
 * left out of every list (for example classes that a reference tree holds as copies of newer test
 * sources, which are not part of the reference).
 */
class ReferenceListsTool {

    /** Enables {@link #pinnedListFromReferenceAgent}. */
    static final String PINNED_LIST_TOOL_ENV = "JMC_STATICINIT_PINNED_LIST_TOOL";

    /** Enables {@link #channelReferencesFromReferenceTree}, and names its input. */
    static final String REF_CLASSES_ENV = "JMC_STATICINIT_REF_CLASSES";

    /**
     * Runs {@link BaseTransformHashes} with the reference agent first on the class path.
     *
     * @param ref the reference agent jar
     * @param mainRoot the input root
     * @param out the output file
     * @throws Exception if the child fails
     */
    private static void baseHashes(String ref, String mainRoot, Path out) throws Exception {
        List<String> cp = new ArrayList<>();
        cp.add(ref);
        cp.add(mainRoot);
        cp.addAll(OffModeIdentityTest.sharedClassPath());
        List<String> cmd = Arrays.asList(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", String.join(File.pathSeparator, cp),
                BaseTransformHashes.class.getName(), mainRoot, out.toString());
        Path log = Files.createTempFile("jmc-refhashes-", ".log");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(600, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
        }
        String text = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
        assertTrue(done && p.exitValue() == 0,
                "generator failed:\n" + text.substring(Math.max(0, text.length() - 4000)));
    }

    /**
     * Keeps the header and the rows of non-excluded classes of a hash list.
     *
     * @param raw the full list
     * @return the kept lines
     * @throws Exception if reading fails
     */
    private static List<String> keep(Path raw) throws Exception {
        List<String> kept = new ArrayList<>();
        for (String line : Files.readAllLines(raw, StandardCharsets.UTF_8)) {
            if (line.startsWith("#") || !OffModeIdentityTest.isExcluded(line.substring(0, line.indexOf(' ')))) {
                kept.add(line);
            }
        }
        return kept;
    }

    /**
     * The {@link BaseTransformHashes} list of this tree's integration-test main output under the
     * reference agent, into {@code build/staticinit-offidentity/base-transform-sha256.txt}.
     *
     * @throws Exception if the child fails
     */
    @Test
    @EnabledIfEnvironmentVariable(named = PINNED_LIST_TOOL_ENV, matches = ".+")
    @EnabledIfEnvironmentVariable(named = OffModeIdentityTest.REF_JAR_ENV, matches = ".+")
    void pinnedListFromReferenceAgent() throws Exception {
        Path dir = Paths.get("build/staticinit-offidentity");
        Files.createDirectories(dir);
        Path raw = dir.resolve("base-transform-sha256.all.txt");
        baseHashes(OffModeIdentityTest.refJar(), OffModeIdentityTest.roots().get(0), raw);
        List<String> kept = keep(raw);
        Files.write(dir.resolve("base-transform-sha256.txt"), kept, StandardCharsets.UTF_8);
        System.out.println("PINNED_ROWS=" + (kept.size() - 1));
        assertTrue(kept.size() > 100, "list too short: " + kept.size());
    }

    /**
     * The inventory (every class of the reference tree's integration-test main and test output,
     * binary names sorted) and the {@link BaseTransformHashes} list of its main output, from the
     * reference tree's {@code integration-test/build/classes/java} directory named by {@code
     * JMC_STATICINIT_REF_CLASSES}; into {@code build/staticinit-channelref/}.
     *
     * @throws Exception if the child fails
     */
    @Test
    @EnabledIfEnvironmentVariable(named = REF_CLASSES_ENV, matches = ".+")
    @EnabledIfEnvironmentVariable(named = OffModeIdentityTest.REF_JAR_ENV, matches = ".+")
    void channelReferencesFromReferenceTree() throws Exception {
        String classes = System.getenv(REF_CLASSES_ENV);
        assertTrue(new File(classes, "main").isDirectory() && new File(classes, "test").isDirectory(),
                "reference classes not found: " + REF_CLASSES_ENV + "=" + classes);
        Path dir = Paths.get("build/staticinit-channelref");
        Files.createDirectories(dir);
        TreeSet<String> inventory = new TreeSet<>();
        for (String sub : new String[] {"main", "test"}) {
            Path root = Paths.get(classes, sub);
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : (Iterable<Path>) walk.filter(f -> f.toString().endsWith(".class"))::iterator) {
                    String rel = root.relativize(p).toString().replace(File.separatorChar, '/');
                    String bin = rel.substring(0, rel.length() - 6).replace('/', '.');
                    if (!OffModeIdentityTest.isExcluded(bin)) {
                        inventory.add(bin);
                    }
                }
            }
        }
        Files.write(dir.resolve("inventory.txt"), inventory, StandardCharsets.UTF_8);
        System.out.println("INVENTORY_ROWS=" + inventory.size());
        Path raw = dir.resolve("base-transform-sha256.all.txt");
        baseHashes(OffModeIdentityTest.refJar(), Paths.get(classes, "main").toString(), raw);
        List<String> kept = keep(raw);
        Files.write(dir.resolve("base-transform-sha256.txt"), kept, StandardCharsets.UTF_8);
        System.out.println("PINNED_ROWS=" + (kept.size() - 1));
        assertTrue(inventory.size() > 100 && kept.size() > 100,
                "too short: " + inventory.size() + ", " + kept.size());
    }
}
