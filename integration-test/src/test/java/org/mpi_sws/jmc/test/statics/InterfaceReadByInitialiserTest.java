package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.INTERFACE_FIELD;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * A field of an interface that the static initialiser of a class reads, under an agent that does
 * not manage static initialisation. JMC runs the initialiser again before every execution, also
 * those of later checks: the field is read in each of them.
 *
 * <p>So every later check in the JVM is refused, whatever it uses. The class needs a JVM of its
 * own. Its methods can share it: they look only at how a message ends, since the interface that it
 * names can be that of an earlier method.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InterfaceReadByInitialiserTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    private static <T> void refused(String strategy, Supplier<T> program) {
        String message = refusalIn(1, strategy, List.of(), program);
        assertTrue(message.startsWith("not supported: class "), message);
        assertTrue(message.endsWith(INTERFACE_FIELD), message);
    }

    /**
     * Java gives the size 1 in every execution. Run again, the initialiser adds a second element
     * to the same list and gives 2.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readInAnInitialiser(String strategy) {
        refused(strategy, InterfaceFieldPrograms::byInitialiser);
    }

    /**
     * Pins that a program which uses neither the class nor the interface is refused as well, more
     * than its values need: the initialiser is run again before it starts.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void laterCheckOfAnotherProgram(String strategy) {
        refused(strategy, InterfaceFieldPrograms::byInitialiser);
        refused(strategy, InterfaceFieldPrograms::harmless);
    }

    /**
     * The initialiser of an interface runs inside the one of a class and assigns 20 to the field
     * of the class, which was 10. Run again, only the class assigns it: 10, and Java gives 20. The
     * initialiser of the class reads a field of the interface.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void interfaceInsideAssignsOuter(String strategy) {
        refused(strategy, InitOrderPrograms.of(strategy)::nestedInterface);
    }

    /**
     * The initialiser of an interface creates an object of a class, whose initialiser finds the
     * second field of the interface unassigned. Run again, it would find the object of the JVM.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsOuterInterface(String strategy) {
        refused(strategy, InitOrderPrograms.of(strategy)::outerInterface);
    }
}
