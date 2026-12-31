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

    /** A helper of a loader, on the class path and without a use. */
    static final String HELPER = "org.mpi_sws.jmcoutside.LoaderHelper";

    /** An outside class without a use, which a scenario makes in memory. */
    static final String GENERATED = "org.mpi_sws.jmcoutside.Generated";

    /** An interface inside the packages, which a scenario writes. */
    static final String FACE = "org.mpi_sws.jmcagentfixtures.hand.Face";

    private static final String INSIDE = "org.mpi_sws.jmcagentfixtures.outside.";

    /** A class inside the packages. */
    static final String NAMES = INSIDE + "Names";

    /** An interface inside the packages that is not public. */
    static final String PACKAGE_ONLY = INSIDE + "PackageOnly";

    /** A class inside the packages with an initializer. */
    static final String HEIRS_BASE = "org.mpi_sws.jmcagentfixtures.heirs.Base";

    /** A subclass of {@link #HEIRS_BASE} that is outside and has static state of its own. */
    static final String HEIR = "org.mpi_sws.jmcoutside.heirs.Heir";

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

        /** As {@link #refused}, for a field of an interface; the whole message. */
        void refusedForInterface(String id, String reader, String field, int executions) {
            fact(
                    id,
                    "not supported: class "
                            + OUTSIDE
                            + reader
                            + ", which is outside the instrumented packages, uses the static field "
                            + INSIDE
                            + field
                            + " of an interface, which is not a constant and is not set again in"
                            + " every execution; declare the field in a class");
            fact(id + "_STARTED", executions);
        }

        /** Whether the child loaded a class. */
        void loaded(String className, boolean want) {
            assertEquals(want, loaded.contains(" " + className + " source:"), className);
        }

        /**
         * The child loaded a class while it transformed {@code Merging}: after the loader was
         * asked for {@code Low}, and before {@code Merging} was loaded itself.
         */
        void loadedDuringTheTransformation(String className) {
            String[] names = {
                OutsideUseScenarios.Asked.class.getName(),
                className,
                "org.mpi_sws.jmcagentfixtures.hand.Merging"
            };
            int last = -1;
            for (String name : names) {
                int at = loaded.indexOf(" " + name + " source:");
                assertTrue(at > last, name + " is not loaded, or too early");
                last = at;
            }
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

    /** The JVM sets the field of an interface once, so the list keeps its element. */
    @Test
    void aFieldOfAnInterfaceIsRefused() throws Exception {
        Run run = run("tag", ON);
        run.loaded(OUTSIDE + "TagReader", true);
        run.refusedForInterface("FIRST", "TagReader", "Tags.USED", 1);
    }

    /** The outside class names the class that inherits the field; the message the interface. */
    @Test
    void aFieldOfAnInterfaceThroughAClassIsRefused() throws Exception {
        Run run = run("tag-through-class", ON);
        run.loaded(OUTSIDE + "TaggedReader", true);
        run.refusedForInterface("FIRST", "TaggedReader", "Tags.USED", 1);
    }

    /**
     * Pins a limit: without the option a use in an outside class is not seen. The first execution
     * finds one element and passes, the second one finds two and fails, which Java never does.
     */
    @Test
    void aFieldOfAnInterfaceIsNotSeenWithoutTheOption() throws Exception {
        Run run = run("tag", OFF);
        run.fact("FIRST", "Assertion error in iteration 1: not one tag");
        run.fact("FIRST_STARTED", 2);
    }

    /** The compiler copies the constant; the other interface is one that the agent leaves out. */
    @Test
    void aConstantAndAnIgnoredInterfaceAreSupported() throws Exception {
        Run run = run("tag-limit", ON);
        run.loaded(OUTSIDE + "TagLimitReader", true);
        run.loaded(OUTSIDE + "IgnoredTagReader", true);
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
        run.fact("FIRST", JmcOutsideUseRecordTest.insideUnseen(INSIDE + "Names"));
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
        run.fact("FIRST", JmcOutsideUseRecordTest.loadedUnseen(LOW));
        run.fact("FIRST_STARTED", 1);
    }

    /**
     * The same again, but the loader that defines the outside class gives its class file. The
     * loader of the transformed class still has none, so the agent loads the class. It scans the
     * class file and finds the superclass {@code Names}, which has static state.
     */
    @Test
    void aSubclassOutsideThatATransformationLoadsWithAClassFileIsRefused() throws Exception {
        Run run = run("file-given", ON);
        run.loaded(LOW, true);
        run.fact("FIRST", OutsideHeirAgentTest.refusal(LOW, INSIDE + "Names"));
        run.fact("FIRST_STARTED", 1);
    }

    /** Here the outside class extends no class inside, and its class file has no use. */
    @Test
    void aClassOutsideThatATransformationLoadsWithAClassFileIsSupported() throws Exception {
        Run run = run("file-given-no-subclass", ON);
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
        run.fact("FIRST", JmcOutsideUseRecordTest.insideUnseen(INSIDE + "Names"));
        run.fact("FIRST_STARTED", 1);
    }

    /** The same loader and transformation, but the program has used {@code Names} before. */
    @Test
    void aClassInsideThatIsLoadedBeforeTheLoaderAsksForItIsSupported() throws Exception {
        run("loader-loads-loaded", ON).passed("FIRST");
    }

    /**
     * The loader loads the outside class {@code NameReader}, which the JVM does not show to the
     * agent. It is on the class path, so its class file is read and the use in it is found.
     */
    @Test
    void aReaderThatALoaderLoadsDuringATransformationIsRefused() throws Exception {
        String reader = OUTSIDE + "NameReader";
        Run run = run("loader-loads-reader", ON);
        run.loadedDuringTheTransformation(reader);
        run.refused("FIRST", "NameReader", "Names.NAME", 1);
    }

    /** The loader asks for an outside class without a use, which was loaded before. */
    @Test
    void aClassOutsideThatIsLoadedBeforeTheLoaderAsksForItIsSupported() throws Exception {
        Run run = run("loader-loads-outside-loaded", ON);
        run.loaded(OUTSIDE + "CounterCaller", true);
        run.passed("FIRST");
    }

    /**
     * A loader uses a helper class for the first time while the agent transforms a class: to
     * give a class file, or to find a class that the agent loads. The helper is on the class
     * path, so its class file is read, and it has no use.
     */
    @Test
    void aHelperOnTheClassPathThatALoaderLoadsRefusesNothing() throws Exception {
        for (String scenario :
                new String[] {"loader-loads-helper", "loader-finds-with-helper"}) {
            Run run = run(scenario, ON);
            run.loadedDuringTheTransformation(HELPER);
            run.passed("FIRST");
        }
        Run run = run("plugin", ON);
        run.loaded(HELPER, true);
        run.passed("FIRST");
    }

    /**
     * The same with a helper that a loader of the program defines. The program is correct and
     * the helper has no use, but the agent calls no such loader to find that out: the check is
     * refused. Without the option it passes.
     */
    @Test
    void aHelperOfAnotherLoaderRefusesACorrectProgram() throws Exception {
        for (String scenario :
                new String[] {"loader-loads-own-helper", "loader-finds-with-own-helper"}) {
            Run on = run(scenario, ON);
            on.loadedDuringTheTransformation(GENERATED);
            on.fact("FIRST", JmcOutsideUseRecordTest.loadedUnseen(GENERATED));
            on.fact("FIRST_STARTED", 1);

            run(scenario, OFF).passed("FIRST");
        }
    }

    /** The class belongs to the loader of the class path, which has no class file of it. */
    @Test
    void aClassWithoutAFileThatIsDefinedDuringATransformationIsRefused() throws Exception {
        Run on = run("loader-defines-helper", ON);
        on.loadedDuringTheTransformation(GENERATED);
        on.fact("FIRST", JmcOutsideUseRecordTest.loadedUnseen(GENERATED));
        on.fact("FIRST_STARTED", 1);

        run("loader-defines-helper", OFF).passed("FIRST");
    }

    /** A plain loader for a directory needs only classes of the JDK to give a class file. */
    @Test
    void aLoaderWithoutClassesOfItsOwnRefusesNothing() throws Exception {
        run("url-loader", ON).passed("FIRST");
    }

    /**
     * A message is logged during a transformation, and the JVM loads classes of the logging
     * library for it. The agent logs with this library itself, so they are not reported.
     */
    @Test
    void classesThatLoggingLoadsDuringATransformationRefuseNothing() throws Exception {
        Run run = run("loader-logs", ON);
        run.loadedDuringTheTransformation("org.apache.logging.log4j.message.StringMapMessage");
        run.passed("FIRST");
    }

    /**
     * The program defines the class outside of a transformation, so the JVM shows it to the
     * agent, which needs no class file from the loader.
     */
    @Test
    void aClassThatTheProgramGeneratesRefusesNothing() throws Exception {
        Run run = run("generated", ON);
        run.loaded(GENERATED, true);
        run.fact("FILE", null);
        run.passed("FIRST");
    }

    /** The JDK generates the class of a proxy; the agent is shown it only in the first case. */
    @Test
    void aProxyRefusesNothing() throws Exception {
        Run run = run("proxy", ON);
        run.fact("OWN_LOADER", true);
        run.passed("FIRST");

        Run during = run("loader-makes-proxy", ON);
        during.loadedDuringTheTransformation(during.result.get("PROXY"));
        during.passed("FIRST");
    }

    /** The class of a proxy for an interface that is not public is in the interface's package. */
    @Test
    void aProxyInsideThatALoaderMakesDuringATransformationRefusesNothing() throws Exception {
        Run run = run("loader-makes-inside-proxy", ON);
        String proxy = run.result.get("PROXY");
        assertNotNull(proxy, run.result.describe());
        assertTrue(proxy.startsWith(INSIDE), proxy);
        run.loadedDuringTheTransformation(proxy);
        run.passed("FIRST");
    }

    /** The class of a lambda is hidden; it is never shown, and a use in it is not looked for. */
    @Test
    void aLambdaOfAnOutsideClassRefusesNothing() throws Exception {
        for (String scenario : new String[] {"lambda", "loader-makes-lambda"}) {
            Run run = run(scenario, ON);
            run.fact("HIDDEN", true);
            run.passed("FIRST");
        }
    }

    /**
     * A JDK before 18 generates a class for a method that is called often by reflection. Later
     * ones generate a hidden class or none.
     */
    @Test
    void reflectionDuringATransformationRefusesNothing() throws Exception {
        Run run = run("loader-reflects", ON);
        if (Runtime.version().feature() < 18) {
            assertTrue(
                    run.loaded.contains(" jdk.internal.reflect.GeneratedMethodAccessor"),
                    "no class was generated");
        }
        run.passed("FIRST");
    }

    /** The loaded classes are compared also after an execution that has failed. */
    @Test
    void aClassLoadedUnseenComesBeforeAFailedAssertion() throws Exception {
        Run on = run("unseen-then-failure", ON);
        on.fact("FIRST", JmcOutsideUseRecordTest.loadedUnseen(GENERATED));
        on.fact("FIRST_STARTED", 1);

        Run off = run("unseen-then-failure", OFF);
        off.fact("FIRST", "Assertion error in iteration 0: the program fails");
        off.fact("FIRST_STARTED", 1);
    }

    /** The loaded classes are compared also if a refused call is recorded already. */
    @Test
    void aClassLoadedUnseenComesBeforeAnEarlierRefusedCall() throws Exception {
        String call = "not supported: the call";
        Run on = run("call-then-unseen", ON);
        on.fact("CAUGHT", call);
        on.fact("FIRST", JmcOutsideUseRecordTest.loadedUnseen(GENERATED));
        on.fact("FIRST_STARTED", 1);

        Run off = run("call-then-unseen", OFF);
        off.fact("CAUGHT", call);
        off.fact("FIRST", call);
        off.fact("FIRST_STARTED", 1);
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
        run.fact("FIRST", JmcOutsideUseRecordTest.insideUnseen(FACE));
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
        run.fact("FIRST", JmcOutsideUseRecordTest.insideUnseen(library));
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
        run.fact("FIRST", JmcOutsideUseRecordTest.insideUnseen(INSIDE + "Names"));
        run.fact("FIRST_STARTED", 1);
    }

    /**
     * With an outside subclass the JVM also loads the class inside that it extends, so that class
     * has no instrumentation, and the message names it: a class without instrumentation comes
     * before a subclass outside, which is found as well. The checked program uses neither.
     */
    @Test
    void anOutsideSubclassThatIsLoadedBeforeTheAgentIsRefused() throws Exception {
        List<String> early = loadedEarly(HEIR);
        Run run = run("counter", ON, early, Collections.emptyList());
        run.loaded(HEIR, true);
        run.fact("FIRST", JmcOutsideUseRecordTest.insideUnseen(HEIRS_BASE));
        run.fact("FIRST_STARTED", 1);
        run("counter", OFF, early, Collections.emptyList()).passed("FIRST");
    }

    /**
     * The outside subclass is loaded while another class is transformed, so the agent is not
     * shown it. The class inside was shown before. The comparison of the loaded classes at the
     * end of the execution finds the subclass and reads its class file. The first program does
     * not use it. The second one is correct and does; its assertion would fail.
     */
    @Test
    void anOutsideSubclassThatIsLoadedUnseenIsRefused() throws Exception {
        Run on = run("loader-loads-heir", ON);
        on.loadedDuringTheTransformation(HEIR);
        String refusal = OutsideHeirAgentTest.refusal(HEIR, HEIRS_BASE);
        on.fact("FIRST", refusal);
        on.fact("FIRST_STARTED", 1);
        on.fact("SECOND", refusal);
        on.fact("SECOND_STARTED", 1);

        Run off = run("loader-loads-heir", OFF);
        off.passed("FIRST");
        off.passed("SECOND");
    }
}
