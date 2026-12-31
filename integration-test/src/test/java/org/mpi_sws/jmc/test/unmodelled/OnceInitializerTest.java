package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.ArrayList;
import java.util.List;

/** Which static initializers the JVM runs only in the first execution. */
class OnceInitializerTest {
    /** Not instrumented, so an initializer that runs once can use it with managed statics too. */
    @JmcIgnoreInstrumentation
    static class Notes {
        private static List<String> seen;
    }

    /** Each class has its own notes: an initializer that runs again does so in the executions of every test. */
    static String note(String by) {
        Notes.seen.add(by + ": " + JmcRuntime.initializerThatRunsOnce());
        return "";
    }

    @JmcIgnoreInstrumentation
    static class Plain {
        static String value = note("Plain");
    }

    static class Instrumented {
        static String value = note("Instrumented");
    }

    enum Color {
        RED;

        static final String VALUE = note("Color");
    }

    /** Instrumented, JMC refuses an interface with such a field. */
    @JmcIgnoreInstrumentation
    interface Constants {
        String VALUE = note("Constants");
    }

    /** Its initializer uses a class whose initializer runs again. */
    @JmcIgnoreInstrumentation
    static class PlainThatUsesInstrumented {
        static String value = Inner.value;
    }

    static class Inner {
        static String value = note("Inner");
    }

    /** What two executions note. */
    private static List<String> notes(String by, Runnable use) throws Exception {
        List<String> kept = new ArrayList<>();
        Notes.seen = kept;
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().numIterations(2).strategyType("random").seed(1L)
                .reportPath("build/test-results/once-initializer").build())
                .check(new JmcFunctionalTestTarget("once", () -> {
                    Notes.seen = kept;
                    use.run();
                }));
        return kept.stream().filter(n -> n.startsWith(by + ": ")).map(n -> n.substring(by.length() + 2)).toList();
    }

    @Test
    void outsideAnInitializer() throws Exception {
        assertEquals(List.of("null", "null"), notes("here", () -> note("here")));
    }

    @Test
    void classThatIsNotInstrumented() throws Exception {
        assertEquals(List.of(Plain.class.getName()), notes("Plain", () -> Plain.value.length()));
    }

    @Test
    void enumAndInterface() throws Exception {
        assertEquals(List.of(Color.class.getName()), notes("Color", () -> Color.VALUE.length()));
        assertEquals(List.of(Constants.class.getName()), notes("Constants", () -> Constants.VALUE.length()));
    }

    @Test
    void initializerThatRunsAgain() throws Exception {
        assertEquals(List.of("null", "null"), notes("Instrumented", () -> Instrumented.value.length()));
        if ("on".equals(System.getProperty("jmc.managedStatics"))) {
            // An initializer that runs once would use a class that is initialized in every execution.
            assertThrows(JmcCheckerException.class,
                    () -> notes("Inner", () -> PlainThatUsesInstrumented.value.length()));
            return;
        }
        assertEquals("null", notes("Inner", () -> PlainThatUsesInstrumented.value.length()).get(0));
    }
}
