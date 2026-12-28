package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The strategy {@code jmt} and the value a map holds for a key, reported as a location of
 * its own ({@link JmtHandRaisedMap}, {@link JmtMapKeyLocationProgram}): accesses to one key
 * of one map are ordered and synchronise, accesses to different keys, or to two maps, are
 * not ordered, and a key of a new map is absent.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtMapKeyLocationTest {

    private static void check(Consumer<JmtMapKeyLocationProgram> program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(100000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "map-key-location",
                        () -> program.accept(new JmtMapKeyLocationProgram()));
        assertTimeoutPreemptively(
                Duration.ofSeconds(120), () -> new JmcModelChecker(config).check(target));
    }

    /** The check has to end with the failure of the program that has this text. */
    private static void reports(String text, Consumer<JmtMapKeyLocationProgram> program) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(program));
        assertTrue(String.valueOf(thrown.getMessage()).contains(text), thrown.toString());
    }

    /** Two puts on different keys of one map are not ordered. */
    @Test
    public void putsOnDifferentKeysAreNotOrdered() {
        reports(
                "both read 0",
                p -> p.notOrdered((m, o) -> m.put("a", "1"), (m, o) -> m.put("b", "2")));
    }

    /** Two puts on the same key of two maps are not ordered. */
    @Test
    public void putsOnTheSameKeyOfTwoMapsAreNotOrdered() {
        reports(
                "both read 0",
                p -> p.notOrdered((m, o) -> m.put("k", "1"), (m, o) -> o.put("k", "2")));
    }

    /** Two gets, here on two keys, are not ordered. */
    @Test
    public void getsAreNotOrdered() {
        reports("both read 0", p -> p.notOrdered((m, o) -> m.get("a"), (m, o) -> m.get("b")));
    }

    /** Two puts on one key: exactly one gets the value of the other and is ordered after it. */
    @Test
    public void putsOnOneKeyAreOrdered() throws Exception {
        check(p -> p.ordered((m, o) -> m.put("k", "a"), (m, o) -> m.put("k", "b")));
    }

    /** Of two puts on one key the first thread's can be the later one. */
    @Test
    public void firstPutCanBeTheLaterOne() {
        reports("the first put was the later one", p -> p.whichPutIsLater(true));
    }

    /** Of two puts on one key the second thread's can be the later one. */
    @Test
    public void secondPutCanBeTheLaterOne() {
        reports("the second put was the later one", p -> p.whichPutIsLater(false));
    }

    /** A get of a key that another thread puts can return the value. */
    @Test
    public void getCanSeeThePut() {
        reports("the get saw the put", p -> p.whetherTheGetSeesThePut(true));
    }

    /** A get of a key that another thread puts can find the key absent. */
    @Test
    public void getCanMissThePut() {
        reports("the get missed the put", p -> p.whetherTheGetSeesThePut(false));
    }

    /** The same for putIfAbsent: exactly one call finds the key absent. */
    @Test
    public void putIfAbsentOnOneKeyIsOrdered() throws Exception {
        check(p -> p.ordered((m, o) -> m.putIfAbsent("k", "a"), (m, o) -> m.putIfAbsent("k", "b")));
    }

    /** A get that returns the value of a put in another thread is ordered after that put. */
    @Test
    public void getThatSeesThePutIsOrderedAfterIt() throws Exception {
        check(JmtMapKeyLocationProgram::putAndGet);
    }

    /**
     * In one thread a key of a new map is absent, then has the value put; the two threads
     * after it are still explored.
     */
    @Test
    public void keyOfNewMapIsAbsent() {
        reports("both read 0", JmtMapKeyLocationProgram::absentThenPresent);
    }
}
