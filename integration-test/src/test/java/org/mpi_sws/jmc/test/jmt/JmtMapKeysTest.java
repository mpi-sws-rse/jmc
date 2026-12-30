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
import java.util.concurrent.ConcurrentHashMap;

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

    /** The map has one location for all keys, which this strategy must not use. */
    @Test
    public void mapOfAnEarlierCheck() throws Exception {
        executions("random", JmtMapKeysProgram::keptMap);
        refused("the current execution has not made", "jmt", JmtMapKeysProgram::keptMap);
    }

    /** The strategy has the content of such a map, and forgets it at the end of the execution. */
    @Test
    public void mapAfterTheCheckThatMadeIt() throws Exception {
        List<ConcurrentHashMap<String, String>> kept = new ArrayList<>();
        executions(
                () -> {
                    ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
                    map.put("a", "1");
                    kept.add(map);
                });
        RuntimeException thrown =
                assertThrows(RuntimeException.class, () -> kept.get(0).get("a"));
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("a check under jmt has made"),
                thrown.toString());
        // A map that is made after the check is an ordinary one.
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>(Map.of("b", "2"));
        assertEquals("2", map.get("b"));
        assertEquals(1, map.size());
    }

    /**
     * The second check makes the map again from its second execution on. The strategy of the third
     * does not know that content, and must not take the entry for absent.
     */
    @Test
    public void mapOfAnEarlierCheckUnderJmt() throws Exception {
        // Initializes the class; refused if the other test has left a map of jmt there.
        rightOrRefused("random", JmtMapKeysProgram::mapOfAnInitializer);
        assertEquals(2, executions(JmtMapKeysProgram::twoExecutions));
        rightOrRefused("jmt", JmtMapKeysProgram::mapOfAnInitializer);
    }

    /** The other direction: the map of the second check has no content for another strategy. */
    @Test
    public void mapOfAnEarlierCheckUnderRandom() throws Exception {
        // Initializes the class; refused if the other test has left a map of jmt there.
        rightOrRefused("random", JmtMapKeysProgram::mapOfAnInitializer);
        assertEquals(2, executions(JmtMapKeysProgram::twoExecutions));
        rightOrRefused("random", JmtMapKeysProgram::mapOfAnInitializer);
    }

    private static void rightOrRefused(String strategy, Program program) throws Exception {
        try {
            executions(strategy, program);
        } catch (JmcCheckerException e) {
            assertTrue(e.getMessage().contains("not supported"), e.getMessage());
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
