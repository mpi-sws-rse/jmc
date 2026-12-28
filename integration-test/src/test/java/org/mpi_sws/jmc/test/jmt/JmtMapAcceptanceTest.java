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
 * What the strategy {@code jmt} has to say about programs that use {@code put}, {@code get} and
 * {@code putIfAbsent} of a {@code ConcurrentHashMap}, by the rules of Java
 * ({@link JmtMapAcceptanceProgram}): calls on different keys are not ordered, calls that hand
 * an element from one thread to another are, and an execution that only the memory model
 * allows is still reported when the program uses a map.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtMapAcceptanceTest {

    private static void check(Consumer<JmtMapAcceptanceProgram> program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(100000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "map-acceptance", () -> program.accept(new JmtMapAcceptanceProgram()));
        assertTimeoutPreemptively(
                Duration.ofSeconds(120), () -> new JmcModelChecker(config).check(target));
    }

    /** The check has to end with the failure of the program that has this text. */
    private static void reports(String text, Consumer<JmtMapAcceptanceProgram> program) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(program));
        System.out.println("PROBE reported=" + thrown.getMessage());
        assertTrue(String.valueOf(thrown.getMessage()).contains(text), thrown.toString());
    }

    /** Two puts on different keys are not ordered: both threads can read 0. */
    @Test
    public void putsOnDifferentKeysAreNotOrdered() {
        reports(
                "different keys: both read 0",
                p -> p.differentKeys(JmtMapAcceptanceProgram.put("a", "1"), JmtMapAcceptanceProgram.put("b", "2")));
    }

    /** A put and a get on different keys are not ordered. */
    @Test
    public void putAndGetOnDifferentKeysAreNotOrdered() {
        reports(
                "different keys: both read 0",
                p -> p.differentKeys(JmtMapAcceptanceProgram.put("a", "1"), JmtMapAcceptanceProgram.get("b")));
    }

    /** Two calls of putIfAbsent on different keys are not ordered. */
    @Test
    public void putIfAbsentOnDifferentKeysIsNotOrdered() {
        reports(
                "different keys: both read 0",
                p -> p.differentKeys(JmtMapAcceptanceProgram.putIfAbsent("a", "1"), JmtMapAcceptanceProgram.putIfAbsent("b", "2")));
    }

    /** Two gets on different keys, of a map without entries, are not ordered. */
    @Test
    public void getsOnDifferentKeysAreNotOrdered() {
        reports(
                "different keys: both read 0",
                p -> p.differentKeys(JmtMapAcceptanceProgram.get("a"), JmtMapAcceptanceProgram.get("b")));
    }

    /** Two puts on one key: exactly one gets the value of the other and is ordered after it. */
    @Test
    public void putsOnTheSameKeyAreOrdered() throws Exception {
        check(p -> p.sameKey(JmtMapAcceptanceProgram.put("k", "a"), JmtMapAcceptanceProgram.put("k", "b")));
    }

    /** The same for putIfAbsent: exactly one call finds the key absent. */
    @Test
    public void putIfAbsentOnTheSameKeyIsOrdered() throws Exception {
        check(p -> p.sameKey(JmtMapAcceptanceProgram.putIfAbsent("k", "a"), JmtMapAcceptanceProgram.putIfAbsent("k", "b")));
    }

    /** A get that returns the value of a put in another thread is ordered after that put. */
    @Test
    public void getThatSeesThePutIsOrderedAfterIt() throws Exception {
        check(JmtMapAcceptanceProgram::putThenGet);
    }

    /** A field written after the puts is not ordered by the map: the lazy value can be 0. */
    @Test
    public void weakOutcomeAfterThePutsIsReported() {
        reports("cached value: 0 returned", JmtMapAcceptanceProgram::lazyValueAfterThePuts);
    }

    /**
     * Two threads call putIfAbsent with keys that are equal and are different objects. The
     * check either explores the program, and then exactly one call finds the key absent in
     * every execution, or it ends because the model does not support such keys. It never ends
     * with two calls that both found the key absent, or both found a value.
     */
    @Test
    public void equalKeysThatAreDifferentObjectsAreOneKey() throws Exception {
        try {
            check(p -> JmtMapAcceptanceProgram.putIfAbsentWithEqualKeys());
        } catch (JmcCheckerException refused) {
            System.out.println("PROBE reported=" + refused.getMessage());
            assertTrue(
                    String.valueOf(refused.getMessage()).contains("not supported"),
                    refused.toString());
        }
    }
}
