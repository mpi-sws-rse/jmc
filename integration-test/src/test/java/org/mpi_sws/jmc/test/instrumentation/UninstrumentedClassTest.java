package org.mpi_sws.jmc.test.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * If the agent cannot instrument a class, the JVM loads it as the compiler wrote it, and its code
 * runs without the scheduling strategy. Every check and every replay of that JVM then ends with
 * "not supported" and the name of the class.
 *
 * <p>The class stays loaded, so each method needs a JVM of its own. This class does not name {@link
 * TooLargeWhenInstrumented} in its code.
 */
@JmcIgnoreInstrumentation
public class UninstrumentedClassTest {

    /** The name of the class that the agent cannot instrument. */
    private static final String CLASS_NAME =
            "org.mpi_sws.jmc.test.instrumentation.TooLargeWhenInstrumented";

    /** What a check says about the class. */
    private static final String REFUSAL =
            "not supported: class " + CLASS_NAME + " could not be instrumented";

    /** Creates a checker with the strategy. */
    private static JmcModelChecker checker(String strategy) throws JmcCheckerException {
        return new JmcModelChecker(
                new JmcCheckerConfiguration.Builder()
                        .numIterations(50)
                        .strategyType(strategy)
                        .seed(1L)
                        .reportPath("build/test-results/jmc-report")
                        .build());
    }

    /** Checks the program with the strategy. */
    private static void check(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        checker(strategy).check(new JmcFunctionalTestTarget("uninstrumented", program));
    }

    /** The check of the program ends with the refusal. */
    private static void refused(String strategy, JmcFunctionalTestTarget.Target program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program));
        assertEquals(REFUSAL, e.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, e.getCause().getClass());
    }

    /** Loads the class outside a check. */
    private static void loadTheClass() throws ClassNotFoundException {
        Class.forName(CLASS_NAME);
    }

    /** The program loads the class during the check; strategy random. */
    @Test
    void loadedDuringTheCheckRandom() {
        refused("random", TooLargeProgram::twoThreads);
    }

    /** The program loads the class during the check; strategy trust. */
    @Test
    void loadedDuringTheCheckTrust() {
        refused("trust", TooLargeProgram::twoThreads);
    }

    /** The class is loaded before the check, whose program does not use it; strategy random. */
    @Test
    void loadedBeforeTheCheckRandom() throws Exception {
        loadTheClass();
        refused("random", SmallProgram::passes);
    }

    /** The class is loaded before the check, whose program does not use it; strategy trust. */
    @Test
    void loadedBeforeTheCheckTrust() throws Exception {
        loadTheClass();
        refused("trust", SmallProgram::passes);
    }

    /** A later check is refused as well, though its program does not use the class. */
    @Test
    void theNextCheckIsRefused() {
        refused("random", TooLargeProgram::twoThreads);
        refused("random", SmallProgram::passes);
    }

    /** The failure is recorded before the class is loaded; the replay comes after. */
    @Test
    void inAReplay() throws Exception {
        JmcCheckerException failure =
                assertThrows(
                        JmcCheckerException.class, () -> check("random", SmallProgram::fails));
        assertEquals(AssertionError.class, failure.getCause().getClass());
        loadTheClass();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget("uninstrumented", SmallProgram::fails);
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> checker("random").replay(target));
        assertEquals(REFUSAL, e.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, e.getCause().getClass());
    }

    /** A class loader that defines a class without giving its name to the JVM. */
    @JmcIgnoreInstrumentation
    private static final class NamelessLoader extends ClassLoader {

        NamelessLoader() {
            super(UninstrumentedClassTest.class.getClassLoader());
        }

        /** Defines the class of the class file; its name is only in the file. */
        Class<?> define(byte[] classFile) {
            return defineClass(null, classFile, 0, classFile.length);
        }
    }

    /** Reads the class file of the class, which does not load the class. */
    private static byte[] classFile() throws IOException {
        String resource = CLASS_NAME.replace('.', '/') + ".class";
        try (InputStream in =
                UninstrumentedClassTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            return in.readAllBytes();
        }
    }

    /** A loader defines the class without a name; the refusal has the name of the class file. */
    @Test
    void definedWithoutAName() throws Exception {
        NamelessLoader loader = new NamelessLoader();
        Class<?> defined = loader.define(classFile());
        assertEquals(CLASS_NAME, defined.getName());
        assertSame(loader, defined.getClassLoader());
        refused("random", SmallProgram::passes);
    }

    /** In a JVM that has not loaded the class, the small program is not refused. */
    @Test
    void notLoaded() throws Exception {
        check("random", SmallProgram::passes);
        check("trust", SmallProgram::passes);
    }
}
