package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.Configuration;
import java.lang.module.ModuleDescriptor;
import java.lang.module.ModuleFinder;
import java.lang.module.ModuleReader;
import java.lang.module.ModuleReference;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.StaticInit;
import org.mpi_sws.jmc.test.statics.closed.CountsInArray;

/**
 * Static state with a superclass that is not accessible: to its subclass, which is in another
 * package, or to JMC, because the superclass is in a closed module of the JDK. Every execution
 * finds the initial values, as in Java. In a closed module of the program itself, JMC refuses what
 * it would have to look at.
 *
 * <p>The tests are skipped if the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InaccessibleClassTest {

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    /** A subclass without static state of its own. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void subclassInAnotherPackage(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 5, InaccessiblePrograms::createsSub);
    }

    /** As the test before, for a subclass that is not to be instrumented. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void ignoredSubclassInAnotherPackage(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 5, InaccessiblePrograms::createsIgnoredSub);
    }

    /** The subclass has a static field but no initialiser; the superclass has one. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void subclassWithStaticInAnotherPackage(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "5 0", InaccessiblePrograms::createsSubWithStatic);
    }

    /** Asserts that the application loader defines the class, in a module closed to JMC. */
    private static void assertInClosedModule(Class<?> type) {
        assertSame(ClassLoader.getSystemClassLoader(), type.getClassLoader());
        assertFalse(
                type.getModule().isOpen(type.getPackageName(), StaticInit.class.getModule()),
                "open to JMC");
    }

    /** A lookup by name of a class of the JDK in such a module. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void classOfAClosedModule(String strategy) throws JmcCheckerException {
        assertInClosedModule(com.sun.tools.javac.Main.class);
        assertTwoRacyChecksInitial(
                strategy,
                true,
                () -> InaccessiblePrograms.looksUp("com.sun.tools.javac.Main"));
    }

    /** A class of the program that extends a class in such a module. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void subclassOfAClassInAClosedModule(String strategy) throws JmcCheckerException {
        assertInClosedModule(com.sun.tools.javac.Main.class);
        assertTwoRacyChecksInitial(strategy, 5, InaccessiblePrograms::createsExtendsTool);
    }

    /** Defines the classes of one package itself, from the files of the class path. */
    @JmcIgnoreInstrumentation
    private static final class PackageLoader extends ClassLoader {
        private final String prefix;

        PackageLoader(String packageName) {
            super(InaccessibleClassTest.class.getClassLoader());
            prefix = packageName + ".";
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(prefix)) {
                return super.loadClass(name, resolve);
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

    /** Finds one module, which has no files of its own: the loader finds its classes. */
    @JmcIgnoreInstrumentation
    private static final class OneModule implements ModuleFinder {
        private final ModuleReference module;

        OneModule(ModuleDescriptor descriptor) {
            module =
                    new ModuleReference(descriptor, null) {
                        @Override
                        public ModuleReader open() throws IOException {
                            throw new IOException("no files");
                        }
                    };
        }

        @Override
        public Optional<ModuleReference> find(String name) {
            return name.equals(module.descriptor().name())
                    ? Optional.of(module)
                    : Optional.empty();
        }

        @Override
        public Set<ModuleReference> findAll() {
            return Set.of(module);
        }
    }

    /** Creates a loader whose classes of the package are in a named module that is not open. */
    private static ClassLoader loaderOfClosedModule(String packageName) {
        String name = "closed.program";
        ModuleDescriptor descriptor =
                ModuleDescriptor.newModule(name)
                        .requires("java.base")
                        .exports(packageName)
                        .build();
        Configuration configuration =
                ModuleLayer.boot()
                        .configuration()
                        .resolve(new OneModule(descriptor), ModuleFinder.of(), Set.of(name));
        ClassLoader loader = new PackageLoader(packageName);
        ModuleLayer.Controller controller =
                ModuleLayer.defineModules(
                        configuration, List.of(ModuleLayer.boot()), module -> loader);
        Module module = controller.layer().findModule(name).orElseThrow();
        // The instrumented classes call JMC, which is on the class path.
        controller.addReads(module, StaticInit.class.getModule());
        return loader;
    }

    /**
     * An interface with a field that is no constant, in a named module of the program that is
     * closed to JMC. JMC cannot look at the interface, and refuses the read of the field. Java
     * gives 1 in every execution.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void interfaceInAClosedModuleOfTheProgramIsRefused(String strategy)
            throws ReflectiveOperationException {
        String packageName = CountsInArray.class.getPackageName();
        ClassLoader loader = loaderOfClosedModule(packageName);
        Class<?> type = loader.loadClass(packageName + ".WithArray");
        assertTrue(type.getModule().isNamed(), "in a named module");
        assertFalse(
                type.getModule().isOpen(packageName, StaticInit.class.getModule()),
                "open to JMC");
        assertNotNull(JmcClassMetadata.lookup(loader, type.getName()), "not instrumented");
        Supplier<?> program =
                (Supplier<?>)
                        loader.loadClass(CountsInArray.class.getName())
                                .getConstructor()
                                .newInstance();
        assertRefused(
                strategy, program::get, type.getName() + " has members that cannot be inspected");
    }
}
