package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertAllInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRacyCheckInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.check;
import static org.mpi_sws.jmc.test.statics.StaticChecks.explored;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.uninstrumented.SwitchTableOutsideOp;

/**
 * A switch on an enum. The compiler adds a class whose static initialiser fills an array with a
 * number for each constant, at the first such switch. That is no part of the program: it must
 * neither keep a thread waiting for the JVM nor count as static state that two tasks use.
 *
 * <p>The JVM runs that initialiser once, so each test takes the classes of its program from a new
 * loader and has a first switch of its own, for each strategy. The strategy trust comes last: if a
 * check hangs, the time limit fails the test, but the check still runs and the JVM refuses every
 * later one. {@link SwitchTableNewEnumTest} has the one program that can hang.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class SwitchTableTest {

    /** Enough iterations for random and pct to lose an addition of two threads. */
    private static final int ITERATIONS = 500;

    private static final String REPORTS = "build/test-results/statics";

    private static final String REPORTS_AN_EVENT =
            " has a static initializer that runs once and reports an event";

    /**
     * Defines the classes of the programs itself, from the files of the class path. It has no
     * parent: whoever runs the tests may have loaded a class of the same name there, and the agent
     * asks a loader and its parents whether an enum is loaded.
     */
    @JmcIgnoreInstrumentation
    private static final class ProgramLoader extends ClassLoader {
        private static final String PROGRAMS =
                SwitchTableTest.class.getPackageName() + ".SwitchTable";

        /** Of a class outside the packages that the agent instruments. */
        private static final String OUTSIDE = SwitchTableOutsideOp.class.getName();

        private final ClassLoader others = SwitchTableTest.class.getClassLoader();

        ProgramLoader() {
            super(null);
        }

        @Override
        protected URL findResource(String name) {
            return others.getResource(name);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            boolean ofProgram =
                    name.startsWith(PROGRAMS) && !name.startsWith(SwitchTableTest.class.getName());
            if (!ofProgram && !name.equals(OUTSIDE)) {
                return others.loadClass(name);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                return loaded != null ? loaded : define(name);
            }
        }

        private Class<?> define(String name) throws ClassNotFoundException {
            try (InputStream in = getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                byte[] bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    /** Whether the compiler has added a class with a table to the class around the program. */
    private static boolean hasTable(Class<?> program) throws IOException {
        Class<?> outer = program.getNestHost();
        for (int i = 1; i <= 3; i++) {
            String file = outer.getName().replace('.', '/') + "$" + i + ".class";
            try (InputStream in = outer.getClassLoader().getResourceAsStream(file)) {
                if (in != null
                        && new String(in.readAllBytes(), StandardCharsets.ISO_8859_1)
                                .contains("$SwitchMap$")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Creates a program from classes that no check has used. */
    static Supplier<Integer> program(Class<?> type)
            throws ReflectiveOperationException, IOException {
        assertTrue(hasTable(type), "this compiler makes no table for " + type.getName());
        return created(type);
    }

    /** As {@link #program}, also for a program without a table. */
    private static Supplier<Integer> created(Class<?> type) throws ReflectiveOperationException {
        ProgramLoader loader = new ProgramLoader();
        Class<?> loaded = loader.loadClass(type.getName());
        assertSame(loader, loaded.getClassLoader());
        Constructor<?> constructor = loaded.getDeclaredConstructor();
        constructor.setAccessible(true);
        @SuppressWarnings("unchecked")
        Supplier<Integer> created = (Supplier<Integer>) constructor.newInstance();
        return created;
    }

    /** Asserts the result in every execution of two checks, the first of which fills the table. */
    private static void assertAlways(int expected, String strategy, Class<?> type)
            throws ReflectiveOperationException, IOException, JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, expected, program(type));
    }

    /** Two threads come to their first switch. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void firstSwitchInTwoThreads(String strategy) throws Exception {
        assertAlways(12, strategy, SwitchTableOneEnum.InThreads.class);
    }

    /** Main has a switch before it starts the threads. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void firstSwitchInMain(String strategy) throws Exception {
        assertAlways(712, strategy, SwitchTableOneEnum.FirstInMain.class);
    }

    /** One of two threads has a switch. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void switchInOneThread(String strategy) throws Exception {
        assertAlways(15, strategy, SwitchTableOneEnum.InOneThread.class);
    }

    /** The compiler makes the same table for a switch expression. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void switchExpression(String strategy) throws Exception {
        assertAlways(21, strategy, SwitchTableOneEnum.Arrows.class);
    }

    /** Each thread switches on another enum, and one class has both arrays; main has used both. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void twoEnums(String strategy) throws Exception {
        assertAlways(12, strategy, SwitchTableTwoEnums.InUse.class);
    }

    /**
     * Both threads switch on one enum. The initialiser of the table also uses another enum for the
     * first time, whose own initialiser does nothing that a check sees.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void secondEnumIsNew(String strategy) throws Exception {
        assertAlways(132, strategy, SwitchTableTwoEnums.class);
    }

    /** The enum is one of the JDK, which the agent does not see. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void dayOfTheWeek(String strategy) throws Exception {
        assertAlways(12, strategy, SwitchTableJdkEnums.Days.class);
    }

    /** As the test before, for an enum in the package of the locks. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void unitOfTime(String strategy) throws Exception {
        assertAlways(34, strategy, SwitchTableJdkEnums.Units.class);
    }

    /** The switches are in a nested, an inner and an anonymous class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedClasses(String strategy) throws Exception {
        assertAlways(123, strategy, SwitchTableNested.class);
    }

    /** The enum itself reads the table. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void switchInAMethodOfTheEnum(String strategy) throws Exception {
        assertAlways(12, strategy, SwitchTableInEnum.InThreads.class);
    }

    /**
     * A check says when the code of an enum uses variables of other classes. The table is a static
     * field of another class, but no variable of the program, so there is nothing to say.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void switchInAMethodOfTheEnumIsNoLimit(String strategy) throws Exception {
        Supplier<Integer> program = program(SwitchTableInEnum.InThreads.class);
        Set<Integer> results = new TreeSet<>();
        JmcModelCheckerReport report =
                check(strategy, ITERATIONS, () -> results.add(program.get()));
        assertEquals(Set.of(12), results);
        String name = SwitchTableInEnum.class.getName();
        List<String> limits = report.getLimits();
        assertTrue(limits.stream().noneMatch(limit -> limit.contains(name)), limits.toString());
        String incomplete = String.valueOf(report.getIncomplete());
        assertFalse(incomplete.contains(name), incomplete);
    }

    /** The table is filled while the JVM initialises the enum, which happens once. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void switchInTheInitialiserOfTheEnum(String strategy) throws Exception {
        assertAlways(132, strategy, SwitchTableInInitialiser.InThreads.class);
    }

    /** The threads lose an addition after their switches in some execution. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void raceNextToASwitch(String strategy) throws Exception {
        List<Integer> seen =
                observe(strategy, ITERATIONS, program(SwitchTableOneEnum.Racy.class));
        Set<Integer> results = new TreeSet<>(seen);
        assertTrue(Set.of(1, 2, 3).containsAll(results), "found " + results);
        assertTrue(results.contains(1) || results.contains(2), "found " + results);
    }

    /** Trust finds all results, with the executions of the same program without a switch. */
    @Test
    void raceNextToASwitchUnderTrust() throws Exception {
        Supplier<Integer> without = program(SwitchTableOneEnum.RacyWithoutSwitch.class);
        Supplier<Integer> with = program(SwitchTableOneEnum.Racy.class);
        Map<Integer, Integer> expected = explored(without::get);
        assertEquals(Set.of(1, 2, 3), expected.keySet());
        assertEquals(expected, explored(with::get));
    }

    /**
     * The initialiser of the table makes the first use of an enum whose constructor makes steps. No
     * other task runs until both initialisers have ended.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void enumThatWorksInsideTheTable(String strategy) throws Exception {
        assertAllInitial(
                12, observe(strategy, 5, program(SwitchTableWorkingEnum.class)), strategy);
    }

    /**
     * As the test before, under trust: the steps of the constructor would be missing from every
     * later execution. Only an agent that manages static initialisation can refuse them; for the
     * other one see {@link SwitchTableNewEnumTest}. The message names the outer one of the two
     * initialisers, which is that of the table.
     */
    @Test
    void enumThatWorksInsideTheTableIsRefusedUnderTrust() throws Exception {
        StaticChecks.assumeManagedStatics();
        assertRefused(
                "trust",
                program(SwitchTableWorkingEnum.class)::get,
                SwitchTableWorkingEnum.class.getName() + "$1" + REPORTS_AN_EVENT);
    }

    /**
     * As {@link #enumThatWorksInsideTheTable}, with an enum that the agent does not instrument, so
     * that only the initialiser of the table can keep the other task out. Else the first thread
     * gives the turn away in the constructor, and the second one waits for the JVM at its switch.
     *
     * <p>The strategy pct changes priorities at steps that it draws from the length of earlier
     * executions, so the enum is first used in the third one. Whether a change falls into the
     * constructor depends on the seed, so there are several, each with new classes.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void outsideEnumThatWorksInsideTheTable(String strategy) throws Exception {
        for (long seed = 1; seed <= 10; seed++) {
            Supplier<Integer> before = created(SwitchTableOutsideEnum.WithoutEnum.class);
            Supplier<Integer> program = program(SwitchTableOutsideEnum.InThreads.class);
            int[] execution = {0};
            List<Integer> seen =
                    observe(
                            strategy,
                            seed,
                            4,
                            () -> ++execution[0] < 3 ? before.get() : program.get());
            assertEquals(List.of(12, 12, 12, 12), seen, strategy + ", seed " + seed);
        }
    }

    /** As the test before, under trust, which refuses the first step of the constructor. */
    @Test
    void outsideEnumThatWorksInsideTheTableIsRefusedUnderTrust() throws Exception {
        StaticChecks.assumeManagedStatics();
        assertRefused(
                "trust",
                program(SwitchTableOutsideEnum.InThreads.class)::get,
                SwitchTableOutsideEnum.class.getName() + "$1" + REPORTS_AN_EVENT);
    }

    /**
     * The initialiser of the table ends with the error of the enum, which main catches. The other
     * threads run after that: nobody waits for an initialiser that has ended. In Java each
     * execution gives 112, but the JVM gives the first error once. Without managed static
     * initialisation the check is therefore refused from its second execution on, as for every
     * class whose initialiser fails. In a later check the JVM gives the error of a later use.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumThatFailsInsideTheTable(String strategy) throws Exception {
        StaticChecks.assumeNoManagedStatics();
        Supplier<Integer> program = program(SwitchTableFailingEnum.Caught.class);
        assertEquals(
                "not supported: the static initializer of class "
                        + SwitchTableFailingEnum.class.getName()
                        + "$1 has ended with an exception (java.lang.ExceptionInInitializerError);"
                        + " JMC cannot run it again, so the check cannot go on",
                refusalIn(2, strategy, List.of(112), program));
        assertAlways(12, strategy, SwitchTableOneEnum.InThreads.class);
        assertRacyCheckInitial(strategy, 212, program, strategy);
    }

    /**
     * The same program with managed static initialisation, which runs the table once in the JVM:
     * nothing is refused. The first check has one execution, as a second one would give 212.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumThatFailsInsideTheManagedTable(String strategy) throws Exception {
        StaticChecks.assumeManagedStatics();
        Supplier<Integer> program = program(SwitchTableFailingEnum.Caught.class);
        assertEquals(List.of(112), observe(strategy, 1, program));
        assertAlways(12, strategy, SwitchTableOneEnum.InThreads.class);
        assertRacyCheckInitial(strategy, 212, program, strategy);
    }

    /** As random, but fails at the beginning and at the end of a static initialiser. */
    @JmcIgnoreInstrumentation
    private static final class FailsAtInitialisers extends RandomSchedulingStrategy {
        private int beginnings;

        FailsAtInitialisers() {
            super(StaticChecks.SEED, REPORTS);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            // First, so that an end finds its beginning.
            super.updateEvent(event);
            JmcRuntimeEvent.Type type = event.getType();
            if (type == JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT) {
                beginnings++;
            }
            if (type == JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT
                    || type == JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT) {
                throw new JmcUnsupportedEventException(type, "this strategy");
            }
        }
    }

    /**
     * The strategy throws when the initialiser of the table tells that it begins, so the
     * initialiser fails there, and throws again when it tells that it ends. It must not count as
     * running after that. Else the next check in this thread is refused: main reads an object
     * there, and then an initialiser that reads it too would seem to run inside the one of the
     * table. The last check shows that the table has failed. With managed static initialisation
     * the runtime keeps no such record of the initialisers that run.
     *
     * <p>The runtime remembers a class whose initialiser has failed until the JVM ends, and takes a
     * class of another loader with the same name for it. So no other test uses the first program.
     * The class of the second one has the same meaning in every loader, or the runtime could look
     * it up in the wrong one and not refuse it.
     */
    @Test
    void strategyFailsAtTheBeginningOfTheTable() throws Exception {
        StaticChecks.assumeNoManagedStatics();
        Supplier<Integer> program = program(SwitchTableUnderFailingStrategy.class);
        FailsAtInitialisers strategy = new FailsAtInitialisers();
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(config -> strategy)
                                .numIterations(1)
                                .reportPath(REPORTS)
                                .build());
        ExceptionInInitializerError thrown =
                assertThrows(
                        ExceptionInInitializerError.class,
                        () -> checker.check(new JmcFunctionalTestTarget("statics", program::get)));
        // The runtime wraps what a strategy throws, and the JVM wraps that.
        assertEquals(HaltExecutionException.class, thrown.getCause().getClass());
        assertEquals(
                JmcUnsupportedEventException.class, thrown.getCause().getCause().getClass());
        assertEquals(1, strategy.beginnings, "the strategy has not seen the table");
        assertEquals(List.of(11, 11, 11), observe("random", 3, ReadsAfterSwitchTable::get));
        assertThrows(NoClassDefFoundError.class, () -> observe("random", 1, program));
    }

    /**
     * As {@link #enumThatFailsInsideTheTable}, but the error ends main and with it the check. A
     * later check is as usual.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumThatFailsInsideTheTableEndsTheCheck(String strategy) throws Exception {
        Supplier<Integer> program = program(SwitchTableFailingEnum.Uncaught.class);
        ExceptionInInitializerError thrown =
                assertThrows(
                        ExceptionInInitializerError.class, () -> observe(strategy, 5, program));
        assertEquals(IllegalStateException.class, thrown.getCause().getClass());
        assertAlways(12, strategy, SwitchTableOneEnum.InThreads.class);
        assertThrows(NoClassDefFoundError.class, () -> observe(strategy, 5, program));
    }
}
