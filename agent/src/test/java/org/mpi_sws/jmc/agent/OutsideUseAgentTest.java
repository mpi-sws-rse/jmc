package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.Opcodes;

import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/**
 * Classes outside the agent's packages that use classes inside them, checked under {@code
 * -javaagent}. Each case runs {@link OutsideUseScenarios} in a JVM of its own, because a use that
 * is not supported is recorded for the life of the JVM and refuses every later check in it.
 *
 * <p>With the option {@code jmcManagedStatics=on} the agent moves the initializer of a class inside
 * the packages {@code org.mpi_sws.jmcagentfixtures}. A class of {@code org.mpi_sws.jmcoutside} is
 * loaded unchanged, and its access to a static field of such a class would not run the initializer.
 */
class OutsideUseAgentTest {

    /** Time after which a child is killed, in seconds. */
    private static final long BOUND = 120;

    /** The class with a use of an absent class, which this test writes. */
    static final String OPTIONAL_USER = "org.mpi_sws.jmcoutside.OptionalUser";

    /** The class with a class file of an unknown version, which this test writes. */
    static final String UNREADABLE = "org.mpi_sws.jmcoutside.Unreadable";

    /** The outside class that the agent loads while it transforms another class. */
    static final String LOW = "org.mpi_sws.jmcoutside.Low";

    /** An interface inside the packages, which a scenario writes. */
    static final String FACE = "org.mpi_sws.jmcagentfixtures.hand.Face";

    private static final String INSIDE = "org.mpi_sws.jmcagentfixtures.outside.";

    /** A class inside the packages. */
    static final String NAMES = INSIDE + "Names";

    private static final String OUTSIDE = "org.mpi_sws.jmcoutside.";

    private static final String ON = ",jmcManagedStatics=on";

    private static final String OFF = "";

    /** Holds the class-load log of a child and the files that a test writes. */
    @TempDir Path dir;

    /** What a child produced: its facts, and the log of the classes it loaded. */
    private static final class Run {
        private final ChildJvm.Result result;
        private final String loaded;

        Run(ChildJvm.Result result, String loaded) {
            this.result = result;
            this.loaded = loaded;
        }

        void fact(String key, Object want) {
            assertEquals(String.valueOf(want), result.get(key), key + ": " + result.describe());
        }

        /** The check passed after all executions of its budget. */
        void passed(String id) {
            fact(id, "pass");
            fact(id + "_STARTED", OutsideUseScenarios.BUDGET);
        }

        /** The check ended as not supported after the given execution. */
        void refused(String id, String reader, String field, int executions) {
            String message = result.get(id);
            assertNotNull(message, result.describe());
            String want =
                    "not supported: class "
                            + OUTSIDE
                            + reader
                            + ", which is outside the instrumented packages, uses the static field "
                            + INSIDE
                            + field
                            + ",";
            assertTrue(message.startsWith(want), message + "\n" + result.describe());
            fact(id + "_STARTED", executions);
        }

        /** Whether the child loaded a class. */
        void loaded(String className, boolean want) {
            assertEquals(want, loaded.contains(" " + className + " source:"), className);
        }
    }

    private Run run(String scenario, String option) throws Exception {
        return run(scenario, option, Collections.emptyList(), Collections.emptyList());
    }

    private Run run(
            String scenario, String option, List<String> firstOptions, List<String> classPath)
            throws Exception {
        File jar = new File("build/libs/agent.jar").getCanonicalFile();
        assertTrue(jar.isFile(), "agent jar missing: " + jar);
        Path log = dir.resolve("loaded.txt");
        List<String> options = new ArrayList<>(firstOptions);
        options.add("-Xlog:class+load=info:file=" + log);
        options.add(
                "-javaagent:"
                        + jar
                        + "="
                        + ManagedStaticsSupport.SCOPE
                        + ",jmcRuntimeJarPath="
                        + jar
                        + option);
        ChildJvm.Result result =
                ChildJvm.run(
                        options,
                        classPath,
                        OutsideUseScenarios.class.getName(),
                        Collections.singletonList(scenario),
                        BOUND);
        assertFalse(result.timedOut, result.describe());
        assertEquals("1", result.get("DONE"), result.describe());
        assertEquals(0, result.exitCode, result.describe());
        Run run = new Run(result, Files.readString(log));
        run.fact("MODE", option.startsWith(ON) ? "on" : "off");
        return run;
    }

    /**
     * The program is correct. With the option on the outside class would read {@code null}, and the
     * check would report an assertion failure that the program does not have.
     */
    @Test
    void aCorrectProgramIsRefusedAndNotReportedAsFailing() throws Exception {
        Run run = run("name", ON);
        run.loaded(OUTSIDE + "NameReader", true);
        run.refused("FIRST", "NameReader", "Names.NAME", 1);
    }

    @Test
    void aCorrectProgramPassesWithoutTheOption() throws Exception {
        Run run = run("name", OFF);
        run.loaded(OUTSIDE + "NameReader", true);
        run.passed("FIRST");
    }

    /**
     * The program fails in every execution. With the option on the outside class would read zero,
     * and the check would pass.
     */
    @Test
    void aFailingProgramIsRefusedAndDoesNotPass() throws Exception {
        run("limit", ON).refused("FIRST", "LimitReader", "Limits.limit", 1);
    }

    @Test
    void aFailingProgramFailsWithoutTheOption() throws Exception {
        Run run = run("limit", OFF);
        run.fact("FIRST", "Assertion error in iteration 0: the limit is one");
        run.fact("FIRST_STARTED", 1);
    }

    /** The reader is on the class path and the program names it, but no execution loads it. */
    @Test
    void aReaderThatIsNotLoadedRefusesNothing() throws Exception {
        Run run = run("not-loaded", ON);
        run.loaded(INSIDE + "Names", true);
        run.loaded(OUTSIDE + "NameReader", false);
        run.passed("FIRST");
    }

    /** A method and a constructor run the initializer when they are entered, in every execution. */
    @Test
    void callsOfAMethodAndAConstructorAreSupported() throws Exception {
        Run run = run("counter", ON);
        run.loaded(OUTSIDE + "CounterCaller", true);
        run.passed("FIRST");
    }

    /** The JVM initializes an enum itself at the access. */
    @Test
    void anEnumConstantIsSupported() throws Exception {
        Run run = run("color", ON);
        run.loaded(OUTSIDE + "ColorReader", true);
        run.passed("FIRST");
    }

    /** The second program does not use the outside class; the record does not say who does. */
    @Test
    void aLaterCheckOfTheSameJvmIsRefusedToo() throws Exception {
        Run run = run("name-then-counter", ON);
        run.refused("FIRST", "NameReader", "Names.NAME", 1);
        run.refused("SECOND", "NameReader", "Names.NAME", 1);
    }

    /**
     * The second execution loads the reader. It reads the right value, because the program has used
     * the class before it, so nothing but the refusal keeps the check from a pass.
     */
    @Test
    void aReaderThatALaterExecutionLoadsEndsTheCheckAfterThatExecution() throws Exception {
        Run run = run("second-execution", ON);
        run.loaded(OUTSIDE + "NameReader", true);
        run.refused("FIRST", "NameReader", "Names.NAME", 2);
    }

    @Test
    void aReaderThatALaterExecutionLoadsPassesWithoutTheOption() throws Exception {
        Run run = run("second-execution", OFF);
        run.loaded(OUTSIDE + "NameReader", true);
        run.passed("FIRST");
    }

    /**
     * The outside class has a method that reads a static field of a class that is not on the class
     * path. The program does not call it; a call throws {@code NoClassDefFoundError}.
     */
    @Test
    void aFieldOfAnAbsentOptionalClassRefusesNothing() throws Exception {
        String internalName = OPTIONAL_USER.replace('.', '/');
        HandStatics.Builder user =
                new HandStatics.Builder(internalName, Opcodes.V17, "java/lang/Object");
        user.staticMethod(
                "present",
                "()I",
                mv -> {
                    mv.visitIntInsn(Opcodes.BIPUSH, 7);
                    mv.visitInsn(Opcodes.IRETURN);
                });
        user.staticMethod(
                "absent",
                "()I",
                mv -> {
                    mv.visitFieldInsn(Opcodes.GETSTATIC, "org/example/Optional", "value", "I");
                    mv.visitInsn(Opcodes.IRETURN);
                });
        Path classes = dir.resolve("classes");
        Path file = classes.resolve(internalName + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, user.bytes());

        Run run =
                run(
                        "optional",
                        ON,
                        Collections.emptyList(),
                        Collections.singletonList(classes.toString()));
        run.loaded(OPTIONAL_USER, true);
        run.passed("FIRST");
        run.fact("ABSENT", "java.lang.NoClassDefFoundError");
    }

    /**
     * The reader is in a package that the agent is told to leave out, below one that it
     * instruments. It is loaded unchanged, as any class outside; instrumented, it is supported.
     */
    @Test
    void aReaderInAnExcludedPackageIsRefused() throws Exception {
        String excluded = "org.mpi_sws.jmcagentfixtures.excluded";
        Run run = run("excluded", ON + ",excludedPackages=" + excluded);
        String message = run.result.get("FIRST");
        assertNotNull(message, run.result.describe());
        assertTrue(
                message.startsWith(
                        "not supported: class "
                                + excluded
                                + ".ExcludedReader, which is outside the instrumented packages,"
                                + " uses the static field "
                                + INSIDE
                                + "Names.NAME,"),
                run.result.describe());
        run.fact("FIRST_STARTED", 1);

        run("excluded", ON).passed("FIRST");
    }

    /**
     * The class file has a version that neither ASM nor the JVM knows. The JVM shows it to the
     * agent and then refuses to define the class. The agent cannot exclude a use in it.
     */
    @Test
    void aClassFileThatCannotBeReadIsRefused() throws Exception {
        String internalName = UNREADABLE.replace('.', '/');
        byte[] classFile =
                new HandStatics.Builder(internalName, Opcodes.V17, "java/lang/Object").bytes();
        // The major version is the unsigned short at offset 6.
        classFile[6] = 0;
        classFile[7] = (byte) 200;
        Path classes = dir.resolve("classes");
        Path file = classes.resolve(internalName + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, classFile);
        List<String> classPath = Collections.singletonList(classes.toString());

        Run on = run("unreadable", ON, Collections.emptyList(), classPath);
        on.fact("LOADED", "java.lang.UnsupportedClassVersionError");
        on.fact("FIRST", JmcOutsideUseRecordTest.unreadable(UNREADABLE));
        on.fact("FIRST_STARTED", 1);

        Run off = run("unreadable", OFF, Collections.emptyList(), classPath);
        off.fact("LOADED", "java.lang.UnsupportedClassVersionError");
        off.passed("FIRST");
    }

    /**
     * The reader names an outside subclass that has no class file and is not loaded yet, which
     * refuses nothing. The access loads the subclass, and with it the field turns out to be one
     * of a class inside the packages.
     */
    @Test
    void aUseThatIsKnownOnlyAfterTheAccessIsRefused() throws Exception {
        Run run = run("late", ON);
        run.passed("FIRST");
        run.refused("SECOND", "LateReader", "Names.NAME", 1);
    }

    /**
     * To transform a class, the agent loads an outside class, and with it {@code Names}, which is
     * inside the packages and not loaded yet. The JVM shows the agent no class that is loaded
     * during a transformation, so {@code Names} has no instrumentation.
     */
    @Test
    void aClassInsideThatATransformationLoadsIsRefused() throws Exception {
        Run run = run("never-shown", ON);
        run.loaded(LOW, true);
        run.loaded(INSIDE + "Names", true);
        run.fact("FIRST", "not supported: class " + INSIDE + "Names could not be instrumented");
        run.fact("FIRST_STARTED", 1);
    }

    /**
     * The same transformation, but the program has used {@code Names} before. No loader gives the
     * class file of the outside class, so a use in it cannot be excluded.
     */
    @Test
    void aClassOutsideThatATransformationLoadsWithoutAClassFileIsRefused() throws Exception {
        Run run = run("shown", ON);
        run.loaded(LOW, true);
        run.fact("FIRST", JmcOutsideUseRecordTest.unreadable(LOW));
        run.fact("FIRST_STARTED", 1);
    }

    /**
     * The same again, but the loader that defines the outside class gives its class file. The
     * loader of the transformed class still has none, so the agent loads the class.
     */
    @Test
    void aClassOutsideThatATransformationLoadsWithAClassFileIsSupported() throws Exception {
        Run run = run("file-given", ON);
        run.loaded(LOW, true);
        run.passed("FIRST");
    }

    /**
     * During a transformation the agent asks a loader of the program for a class file, and that
     * loader loads {@code Names} before it answers. The JVM does not show {@code Names} to the
     * agent.
     */
    @Test
    void aClassInsideThatALoaderLoadsDuringATransformationIsRefused() throws Exception {
        Run run = run("loader-loads", ON);
        run.loaded(INSIDE + "Names", true);
        run.fact("FIRST", "not supported: class " + INSIDE + "Names could not be instrumented");
        run.fact("FIRST_STARTED", 1);
    }

    /** The same loader and transformation, but the program has used {@code Names} before. */
    @Test
    void aClassInsideThatIsLoadedBeforeTheLoaderAsksForItIsSupported() throws Exception {
        run("loader-loads-loaded", ON).passed("FIRST");
    }

    /** The loader loads the outside class {@code NameReader}, which the agent never sees. */
    @Test
    void aReaderThatALoaderLoadsDuringATransformationIsRefused() throws Exception {
        String reader = OUTSIDE + "NameReader";
        Run run = run("loader-loads-reader", ON);
        run.loaded(reader, true);
        run.fact("FIRST", JmcOutsideUseRecordTest.unreadable(reader));
        run.fact("FIRST_STARTED", 1);
    }

    /** The loader asks for an outside class without a use, which was loaded before. */
    @Test
    void aClassOutsideThatIsLoadedBeforeTheLoaderAsksForItIsSupported() throws Exception {
        Run run = run("loader-loads-outside-loaded", ON);
        run.loaded(OUTSIDE + "CounterCaller", true);
        run.passed("FIRST");
    }

    /**
     * During a transformation the agent loads an outside class, and the loading fails at an
     * absent interface. By then the JVM has loaded an interface inside the packages, which stays.
     */
    @Test
    void aClassInsideThatAFailedLoadLeavesBehindIsRefused() throws Exception {
        Run run = run("failed-load", ON);
        run.loaded(FACE, true);
        run.loaded(LOW, false);
        run.fact("FIRST", "not supported: class " + FACE + " could not be instrumented");
        run.fact("FIRST_STARTED", 1);
    }

    /** The same failure, but the interface was loaded, and shown to the agent, before. */
    @Test
    void aClassInsideThatIsLoadedBeforeTheFailedLoadIsSupported() throws Exception {
        Run run = run("failed-load-loaded", ON);
        run.loaded(FACE, true);
        run.loaded(LOW, false);
        run.passed("FIRST");
    }

    /**
     * The JVM option of an agent that loads a class before the JMC agent starts.
     *
     * @param className the class to load
     * @return the option
     * @throws Exception if the jar of the agent cannot be written
     */
    private List<String> loadedEarly(String className) throws Exception {
        Manifest manifest = new Manifest();
        Attributes attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        attributes.putValue("Premain-Class", OUTSIDE + "EarlyLoader");
        Path jar = dir.resolve("early.jar");
        try (OutputStream out = Files.newOutputStream(jar)) {
            new JarOutputStream(out, manifest).close();
        }
        return Collections.singletonList("-javaagent:" + jar + "=" + className);
    }

    /** The agent is not shown a class that is loaded before it; the checked program is another. */
    @Test
    void aReaderThatIsLoadedBeforeTheAgentIsRefused() throws Exception {
        List<String> early = loadedEarly(OUTSIDE + "NameReader");
        run("counter", ON, early, Collections.emptyList())
                .refused("FIRST", "NameReader", "Names.NAME", 1);
        run("counter", OFF, early, Collections.emptyList()).passed("FIRST");
    }

    /**
     * The packages cover a class that the agent itself loads before it can instrument one. The
     * agent takes a package as the beginning of a class name, so this names the one class {@code
     * LogManager}; the rest of the library stays outside and works as usual.
     */
    @Test
    void aLibraryClassOfTheAgentThatIsInsideIsRefused() throws Exception {
        String library = "org.apache.logging.log4j.LogManager";
        // The last value of a repeated option counts.
        Run run =
                run(
                        "counter",
                        ON
                                + ",instrumentingPackages=org.mpi_sws.jmcagentfixtures;"
                                + library);
        run.fact("FIRST", "not supported: class " + library + " could not be instrumented");
        run.fact("FIRST_STARTED", 1);
    }

    /**
     * The agent does not scan its own libraries among the classes loaded before it. A reader in a
     * package whose name only begins like theirs is no part of them.
     */
    @Test
    void anEarlyReaderInAPackageNamedLikeALibraryOfTheAgentIsRefused() throws Exception {
        Path classes = dir.resolve("classes");
        for (String name :
                new String[] {
                    "org.apache.logging.log4jx.Reader", "org.objectweb.asmuser.Reader"
                }) {
            String internalName = name.replace('.', '/');
            HandStatics.Builder reader =
                    new HandStatics.Builder(internalName, Opcodes.V17, "java/lang/Object");
            reader.staticMethod(
                    "read",
                    "()Ljava/lang/String;",
                    mv -> {
                        mv.visitFieldInsn(
                                Opcodes.GETSTATIC,
                                INSIDE.replace('.', '/') + "Names",
                                "NAME",
                                "Ljava/lang/String;");
                        mv.visitInsn(Opcodes.ARETURN);
                    });
            Path file = classes.resolve(internalName + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, reader.bytes());

            Run run =
                    run(
                            "counter",
                            ON,
                            loadedEarly(name),
                            Collections.singletonList(classes.toString()));
            run.loaded(name, true);
            run.fact("FIRST", JmcOutsideUseRecordTest.use(name, INSIDE + "Names.NAME"));
            run.fact("FIRST_STARTED", 1);
        }
    }

    /** A class inside the packages that is loaded before the agent has no instrumentation. */
    @Test
    void aClassInsideThatIsLoadedBeforeTheAgentIsRefused() throws Exception {
        List<String> early = loadedEarly(INSIDE + "Names");
        Run run = run("counter", ON, early, Collections.emptyList());
        run.fact("FIRST", "not supported: class " + INSIDE + "Names could not be instrumented");
        run.fact("FIRST_STARTED", 1);
    }
}
