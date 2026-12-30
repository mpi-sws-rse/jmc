package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * With the option omitted or {@code off}, the agent's output for the corpus of {@link
 * OffModeIdentityTest} equals that of a reference agent byte for byte. The reference is a jar built
 * outside this tree, named by the environment variable {@code JMC_STATICINIT_REF_AGENT_JAR}. Both
 * agents transform the same files, with the same class path except for the agent jar at its head.
 *
 * <p>Without the variable the test is skipped. The reason is also printed, because the results that
 * Gradle writes only say that a test was skipped, and hold what it has printed.
 *
 * <p>The reference to use is the agent built from the commit that a change is based on, if the
 * change claims to leave the class files of the default mode as they are. If a change alters the
 * default mode on purpose, the comparison decides nothing: the variable is then left unset, a
 * sample of the classes that differ is looked at, and each difference is traced to its cause.
 */
class OffModeReferenceIdentityTest {

    /**
     * The agent of this tree, option omitted and {@code off}, produces the reference agent's bytes
     * for every class of the corpus.
     *
     * @throws Exception if a child fails
     */
    @Test
    void offAndOmittedMatchTheReferenceAgent() throws Exception {
        if (System.getenv(OffModeIdentityTest.REF_JAR_ENV) == null) {
            String reason = "skipped: the environment variable " + OffModeIdentityTest.REF_JAR_ENV
                    + " is not set. It names the jar of a reference agent, and this test compares"
                    + " the class files that the two agents produce in the default mode.";
            System.out.println(reason);
            assumeTrue(false, reason);
        }
        String refJar = OffModeIdentityTest.refJar();
        String args = OffModeIdentityTest.ARGS;
        Path dir = Paths.get("build/staticinit-offidentity");
        Files.createDirectories(dir);
        String mine = new File("build/libs/agent.jar").getCanonicalPath();
        Map<String, String> ref =
                OffModeIdentityTest.list(refJar, args, dir.resolve("reference.txt"));
        Map<String, String> omitted =
                OffModeIdentityTest.list(mine, args, dir.resolve("change-omitted.txt"));
        Map<String, String> off = OffModeIdentityTest.list(
                mine, args + ",jmcManagedStatics=off", dir.resolve("change-off.txt"));
        System.out.println("CORPUS_SIZE=" + ref.size());
        assertTrue(ref.size() > 100, "corpus too small: " + ref.size());
        assertEquals(List.of(), OffModeIdentityTest.diff(ref, omitted), "omitted vs reference");
        assertEquals(List.of(), OffModeIdentityTest.diff(ref, off), "off vs reference");
    }
}
