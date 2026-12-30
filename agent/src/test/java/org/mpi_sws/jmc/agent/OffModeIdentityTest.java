package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The agent's output for a fixed corpus — every class of {@code integration-test}'s main and test
 * output and of {@code core}'s test output — is the same with the option omitted and {@code off}.
 * Each list comes from {@link TransformHashLister} in a child JVM and is written to {@code
 * build/staticinit-offidentity/}. {@link OffModeReferenceIdentityTest} compares the same lists
 * with those of another build of the agent.
 *
 * <p>The corpus must be compiled: run with the extra Gradle tasks {@code
 * :integration-test:testClasses :core:testClasses}, or after runs of those modules. Classes whose
 * binary name starts with one of the prefixes in {@code JMC_STATICINIT_CORPUS_EXCLUDE}
 * (semicolon-separated) are left out of the corpus.
 */
class OffModeIdentityTest {

    /** Agent arguments: everything of JMC's own test programs in scope. */
    static final String ARGS = "instrumentingPackages=org.mpi_sws.jmc";

    /** Environment variable naming the reference agent jar. */
    static final String REF_JAR_ENV = "JMC_STATICINIT_REF_AGENT_JAR";

    /** Environment variable with binary-name prefixes left out of every corpus. */
    static final String EXCLUDE_ENV = "JMC_STATICINIT_CORPUS_EXCLUDE";

    /** Corpus roots, relative to the agent project. */
    private static final String[] ROOTS = {
        "../integration-test/build/classes/java/main",
        "../integration-test/build/classes/java/test",
        "../core/build/classes/java/test",
    };

    /**
     * The canonical corpus roots, checked to exist and hold class files.
     *
     * @return the roots
     * @throws Exception if one is missing
     */
    static List<String> roots() throws Exception {
        List<String> out = new ArrayList<>();
        for (String r : ROOTS) {
            File f = new File(r).getCanonicalFile();
            assertTrue(f.isDirectory(), "corpus root missing (build it first): " + f);
            out.add(f.getPath());
        }
        return out;
    }

    /**
     * The excluded binary-name prefixes.
     *
     * @return the value of {@link #EXCLUDE_ENV}, or the empty string
     */
    static String excluded() {
        String e = System.getenv(EXCLUDE_ENV);
        return e == null ? "" : e;
    }

    /**
     * Whether a binary name is left out by {@link #EXCLUDE_ENV}.
     *
     * @param bin the binary name
     * @return {@code true} if it starts with one of the prefixes
     */
    static boolean isExcluded(String bin) {
        for (String p : excluded().split(";")) {
            if (!p.isEmpty() && bin.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * This JVM's class path without the agent's own main output and jar.
     *
     * @return the entries
     * @throws Exception if paths cannot be resolved
     */
    static List<String> sharedClassPath() throws Exception {
        String agentMain = new File("build/classes/java/main").getCanonicalPath();
        String agentRes = new File("build/resources/main").getCanonicalPath();
        String agentJar = new File("build/libs/agent.jar").getCanonicalPath();
        List<String> out = new ArrayList<>();
        for (String e : System.getProperty("java.class.path").split(File.pathSeparator)) {
            String c = new File(e).getCanonicalPath();
            if (!c.equals(agentMain) && !c.equals(agentRes) && !c.equals(agentJar)) {
                out.add(e);
            }
        }
        return out;
    }

    /**
     * The reference agent jar named by {@link #REF_JAR_ENV}.
     *
     * @return its path
     */
    static String refJar() {
        String refJar = System.getenv(REF_JAR_ENV);
        assertTrue(refJar != null && new File(refJar).isFile(), "reference agent jar not found: " + REF_JAR_ENV + "=" + refJar);
        return refJar;
    }

    /**
     * Runs the lister with an agent jar at the head of the class path.
     *
     * @param jar the agent jar
     * @param args the agent arguments
     * @param out the output file
     * @return the list: binary name to "input-hash output"
     * @throws Exception if the child fails
     */
    static Map<String, String> list(String jar, String args, Path out) throws Exception {
        List<String> cp = new ArrayList<>();
        cp.add(jar);
        cp.addAll(roots());
        cp.addAll(sharedClassPath());
        List<String> cmd = new ArrayList<>(Arrays.asList(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(),
                "-D" + TransformHashLister.EXCLUDE_PROPERTY + "=" + excluded(),
                "-cp", String.join(File.pathSeparator, cp),
                TransformHashLister.class.getName(), args, out.toString()));
        cmd.addAll(roots());
        Path log = Files.createTempFile("jmc-offidentity-", ".log");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(600, TimeUnit.SECONDS);
        String text = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
        if (!done) {
            p.destroyForcibly();
        }
        assertTrue(done && p.exitValue() == 0 && text.contains("LISTED="),
                "lister failed for " + jar + " " + args + ":\n" + text.substring(Math.max(0, text.length() - 4000)));
        Map<String, String> m = new LinkedHashMap<>();
        for (String line : Files.readAllLines(out, StandardCharsets.UTF_8)) {
            int s = line.indexOf(' ');
            m.put(line.substring(0, s), line.substring(s + 1));
        }
        return m;
    }

    /**
     * Mismatching entries of two lists.
     *
     * @param ref the reference
     * @param got the other
     * @return up to 40 descriptions, then a count
     */
    static List<String> diff(Map<String, String> ref, Map<String, String> got) {
        List<String> out = new ArrayList<>();
        int n = 0;
        for (Map.Entry<String, String> e : ref.entrySet()) {
            String g = got.get(e.getKey());
            if (!e.getValue().equals(g)) {
                if (n++ < 40) {
                    out.add(e.getKey() + ": ref " + e.getValue() + " / got " + g);
                }
            }
        }
        for (String k : got.keySet()) {
            if (!ref.containsKey(k) && n++ < 40) {
                out.add(k + ": not in reference");
            }
        }
        if (n > 40) {
            out.add("... " + n + " mismatches in total");
        }
        return out;
    }

    /**
     * Option omitted and {@code off} give the same bytes, and option {@code
     * on} differs for at least the classes with static state (so the comparison can fail).
     *
     * @throws Exception if a child fails
     */
    @Test
    void offEqualsOmittedAndOnDiffers() throws Exception {
        Path dir = Paths.get("build/staticinit-offidentity");
        Files.createDirectories(dir);
        String mine = new File("build/libs/agent.jar").getCanonicalPath();
        Map<String, String> omitted = list(mine, ARGS, dir.resolve("change-omitted.txt"));
        Map<String, String> off = list(mine, ARGS + ",jmcManagedStatics=off", dir.resolve("change-off.txt"));
        Map<String, String> on = list(mine, ARGS + ",jmcManagedStatics=on", dir.resolve("change-on.txt"));
        System.out.println("CORPUS_SIZE=" + omitted.size());
        assertEquals(new ArrayList<String>(), diff(omitted, off), "off vs omitted");
        int differing = 0;
        for (Map.Entry<String, String> e : omitted.entrySet()) {
            if (!e.getValue().equals(on.get(e.getKey()))) {
                differing++;
            }
        }
        System.out.println("ON_DIFFERS=" + differing);
        assertTrue(differing > 0, "option on changes no class: the comparison would be vacuous");
    }
}
