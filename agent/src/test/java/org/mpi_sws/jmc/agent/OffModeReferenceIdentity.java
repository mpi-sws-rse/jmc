package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * Run by hand: with the option omitted or {@code off}, the agent's output for the corpus of {@link
 * OffModeIdentityTest} equals that of a reference agent byte for byte. The reference is a jar built
 * outside this tree, named by the environment variable {@code JMC_STATICINIT_REF_AGENT_JAR}. Both
 * agents transform the same files, with the same class path except for the agent jar at its head.
 *
 * <p>The test fails without the variable. It is disabled in {@code scripts/integration-tests.sh},
 * which sets {@code JMC_TESTS_RUN} and does not count a class whose name does not end in {@code
 * Test}.
 */
class OffModeReferenceIdentity {

    /**
     * The agent of this tree, option omitted and {@code off}, produces the reference agent's bytes
     * for every class of the corpus.
     *
     * @throws Exception if a child fails
     */
    @Test
    @DisabledIfEnvironmentVariable(named = "JMC_TESTS_RUN", matches = ".+")
    void offAndOmittedMatchTheReferenceAgent() throws Exception {
        if (System.getenv(OffModeIdentityTest.REF_JAR_ENV) == null) {
            fail("no reference agent to compare with; run " + OffModeIdentityTest.REF_JAR_ENV
                    + "=/path/to/reference/agent.jar ./gradlew :agent:test --tests "
                    + OffModeReferenceIdentity.class.getName());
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
