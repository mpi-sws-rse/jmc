package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/** {@link JmtMapKeysProgram} under {@code jmt}. Run with the task {@code testReadValues}. */
@JmcIgnoreInstrumentation
public class JmtMapKeysTest {

    private static JmcModelCheckerReport lastReport;

    private interface Program {
        void run() throws InterruptedException;
    }

    private static int executions(Program program) throws Exception {
        return executions("jmt", program);
    }

    private static void refused(String text, String strategy, Program program) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> executions(strategy, program));
        String message = String.valueOf(thrown.getMessage());
        assertTrue(message.contains("not supported") && message.contains(text), message);
    }

    private static int executions(String strategy, Program program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(1000)
                        .seed(1L)
                        .build();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "map-keys",
                        () -> {
                            try {
                                program.run();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        lastReport = new JmcModelChecker(config).check(target);
        return lastReport.getTotalIterations();
    }

    @Test
    public void kinds() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::kinds));
    }

    @Test
    public void nulls() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::nulls));
    }

    @Test
    public void changedAfterALookup() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::changedAfterALookup));
    }

    @Test
    public void callsOfGet() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::callsOfGet));
    }

    @Test
    public void newKeyInAThread() {
        refused("main has not put into the map", "jmt", JmtMapKeysProgram::newKeyInAThread);
    }

    /**
     * A lookup is a volatile read, so it never waits for an object that another thread has still to
     * write: values that are objects give the outcomes that numbers give, and no execution is missing.
     */
    @Test
    public void lookupOfAnObjectThatIsPutMeanwhile() throws Exception {
        for (Supplier<Object> value : List.<Supplier<Object>>of(() -> 1, () -> "b", Object::new)) {
            Set<String> read = new TreeSet<>();
            executions(() -> JmtMapKeysProgram.lookupAndFlag(value, false, read));
            assertNull(lastReport.getIncomplete());
            // Not "true 0": the write of the field happens before the put, and that before the lookup.
            assertEquals(Set.of("false 0", "false 2", "true 2"), read);
            Set<String> written = new TreeSet<>();
            executions(() -> JmtMapKeysProgram.lookupAndFlag(value, true, written));
            assertNull(lastReport.getIncomplete());
            assertEquals(Set.of("false 1", "false 2", "true 1"), written);
        }
    }

    /**
     * Not "1 true": the read happens before the put, that before the lookup, and that before the write.
     * The strategy also makes runs that it rejects at their end, so an outcome counts only if the check
     * reports it.
     */
    @Test
    public void objectIsPutAfterARacyRead() throws Exception {
        for (Supplier<Object> value : List.<Supplier<Object>>of(() -> 1, () -> "b", Object::new)) {
            for (String outcome : List.of("0 false", "0 true", "1 false")) {
                JmcCheckerException found =
                        assertThrows(
                                JmcCheckerException.class,
                                () ->
                                        executions(
                                                () ->
                                                        JmtMapKeysProgram.racyReadAndPut(
                                                                value, outcome)));
                String message = String.valueOf(found.getMessage());
                assertTrue(message.contains(JmtMapKeysProgram.FAILURE + outcome), message);
            }
            assertEquals(3, executions(() -> JmtMapKeysProgram.racyReadAndPut(value, "1 true")));
            assertNull(lastReport.getIncomplete());
        }
    }

    /** The map has one location for all keys, which this strategy must not use. */
    @Test
    public void mapOfAnEarlierCheck() throws Exception {
        List<Map<String, String>> kept = new ArrayList<>();
        executions("random", () -> JmtMapKeysProgram.keptMap(kept));
        refused("the current execution has not made", "jmt", () -> JmtMapKeysProgram.keptMap(kept));
    }

    /** The strategy has the content of such a map, and forgets it at the end of the execution. */
    @Test
    public void mapAfterTheCheckThatMadeIt() throws Exception {
        List<Map<String, String>> kept = new ArrayList<>();
        assertEquals(1, executions(() -> JmtMapKeysProgram.keptMap(kept)));
        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> JmtMapKeysProgram.keptMap(kept));
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("made by a check under jmt"),
                thrown.toString());
        refused("made by a check under jmt", "random", () -> JmtMapKeysProgram.keptMap(kept));
        assertEquals(1, JmtMapKeysProgram.sizeOfANewMap(), "a map made outside is an ordinary one");
    }

    /** An old map must not count as empty: its entries are lost with the execution that has put them. */
    @Test
    public void mapOfAnEarlierCheckUnderJmt() throws Exception {
        List<Map<String, String>> kept = new ArrayList<>();
        executions(() -> JmtMapKeysProgram.keptMap(kept));
        refused("the current execution has not made", "jmt", () -> JmtMapKeysProgram.keptMap(kept));
    }

    /** The same inside one check, which has two executions. */
    @Test
    public void mapOfAnEarlierExecution() {
        List<Map<String, String>> kept = new ArrayList<>();
        refused(
                "the current execution has not made",
                "jmt",
                () -> {
                    JmtMapKeysProgram.keptMap(kept);
                    JmtMapKeysProgram.twoExecutions();
                });
        assertEquals(1, kept.size());
    }

    /** Whether the initializer of the program puts an entry into its map. */
    static boolean initializerPuts;

    /** Every execution runs the initializer again, so the map is always one of its own. */
    @Test
    public void mapOfAnInitializer() throws Exception {
        initializerPuts = true;
        try {
            for (String strategy : List.of("random", "jmt", "jmt", "random")) {
                executions(strategy, JmtMapKeysProgram::mapOfAnInitializer);
            }
            assertEquals(2, executions(JmtMapKeysProgram::twoExecutions));
        } finally {
            initializerPuts = false;
        }
    }

    @Test
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void loopOfLookups() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> executions(JmtMapKeysProgram::loopOfLookups));
        assertTrue(thrown.getMessage().contains("more than 100000 events"), thrown.getMessage());
    }

    /**
     * The strategy explores the six orders of the four calls, although they have three outcomes. In none
     * of them both get null, which the formal rule of the documentation does not exclude; so the report
     * has to name the limit. A program with one thread, or with put alone, has no such limit.
     */
    @Test
    public void bothGetNull() throws Exception {
        assertEquals(6, executions(JmtMapKeysProgram::eachGetsTheOther));
        assertTrue(lastReport.getLimits().toString().contains("each call is one action"));
        assertEquals(
                "each call of a ConcurrentHashMap is one action in the order Java gives the volatile"
                        + " accesses and the locks",
                lastReport.getAssumption());
        executions(JmtMapKeysProgram::callsOfGet);
        assertEquals(0, lastReport.getLimits().size());
        assertNull(lastReport.getAssumption());
        assertEquals(2, executions(JmtMapKeysProgram::twoPuts));
        assertEquals(0, lastReport.getLimits().size());
        assertNull(lastReport.getAssumption());
    }

    /** The two threads put in one order or the other. */
    @Test
    public void usedByMainBefore() throws Exception {
        assertEquals(2, executions(JmtMapKeysProgram::usedByMainBefore));
    }
}
