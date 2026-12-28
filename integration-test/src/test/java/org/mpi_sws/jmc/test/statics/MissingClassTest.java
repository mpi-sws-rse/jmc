package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * Static state of a class with a member that names a class which is absent at run time, such as
 * that of an optional library. Java never looks for the absent class, because the member is not
 * used.
 *
 * <p>The tests are skipped if the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class MissingClassTest {

    private static final String INTERFACE = "is an interface with a field that is not a constant";

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    /** Defines the classes of the programs, and finds neither the absent one nor its file. */
    @JmcIgnoreInstrumentation
    private static final class LoaderWithout extends ClassLoader {
        private final String programs = MissingClassPrograms.class.getName();
        private final String missing = MissingClassPrograms.Missing.class.getName();

        LoaderWithout() {
            super(MissingClassTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(missing)) {
                throw new ClassNotFoundException(name);
            }
            if (!name.equals(programs) && !name.startsWith(programs + "$")) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                return loaded != null ? loaded : define(name);
            }
        }

        private Class<?> define(String name) throws ClassNotFoundException {
            String file = name.replace('.', '/') + ".class";
            try (InputStream in = getResourceAsStream(file)) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                byte[] bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }

        @Override
        public URL getResource(String name) {
            return name.equals(missing.replace('.', '/') + ".class")
                    ? null
                    : super.getResource(name);
        }
    }

    /** Creates a program whose classes a new loader defines, without the absent class. */
    private static Supplier<Integer> program(Class<?> program, Class<?> naming)
            throws ReflectiveOperationException {
        LoaderWithout loader = new LoaderWithout();
        Class<?> loaded = loader.loadClass(program.getName());
        assertSame(loader, loaded.getClassLoader());
        Class<?> namesMissing = loader.loadClass(naming.getName());
        assertThrows(
                NoClassDefFoundError.class,
                () -> {
                    namesMissing.getDeclaredMethods();
                    namesMissing.getDeclaredFields();
                });
        Constructor<?> constructor = loaded.getDeclaredConstructor();
        constructor.setAccessible(true);
        @SuppressWarnings("unchecked")
        Supplier<Integer> created = (Supplier<Integer>) constructor.newInstance();
        return created;
    }

    /** Every execution finds the initial value of the static field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldOfAClassThatNamesAnAbsentClass(String strategy)
            throws ReflectiveOperationException, JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy,
                5,
                program(
                        MissingClassPrograms.ReadsField.class,
                        MissingClassPrograms.HasOptional.class));
    }

    /**
     * A thread fails in Java, because of the value of a static field; another field of its class
     * has the absent type. The check may end with that failure or as not supported, but it must
     * not pass.
     */
    private static void assertDoesNotPass(String strategy, Class<?> programType)
            throws ReflectiveOperationException {
        Supplier<Integer> program =
                program(programType, MissingClassPrograms.HasOptionalField.class);
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> StaticChecks.check(strategy, 5, program::get));
        Throwable cause = thrown.getCause();
        assertTrue(
                cause instanceof AssertionError || cause instanceof JmcUnsupportedFeatureException,
                () -> "another failure: " + thrown + ", cause " + cause);
    }

    /** The failure of a thread that reads a class with a field of the absent type. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void failureInAThreadIsNotLost(String strategy) throws ReflectiveOperationException {
        assertDoesNotPass(strategy, MissingClassPrograms.ThreadFails.class);
    }

    /** As the test before, for a thread that catches every exception. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void failureInAThreadThatCatchesIsNotLost(String strategy)
            throws ReflectiveOperationException {
        assertDoesNotPass(strategy, MissingClassPrograms.ThreadFailsAndCatches.class);
    }

    /** An interface that names the absent class, and has a default method, is refused. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void interfaceThatNamesAnAbsentClassIsRefused(String strategy)
            throws ReflectiveOperationException {
        Supplier<Integer> program =
                program(
                        MissingClassPrograms.CreatesObject.class,
                        MissingClassPrograms.WithOptional.class);
        assertRefused(
                strategy,
                program::get,
                MissingClassPrograms.WithOptional.class.getName() + " " + INTERFACE);
    }
}
