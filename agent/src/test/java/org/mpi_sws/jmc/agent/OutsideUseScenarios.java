package org.mpi_sws.jmc.agent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.message.StringMapMessage;
import org.mpi_sws.jmc.agent.JmcOutsideUseScanTest.Source;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmcagentfixtures.heirs.HeirPrograms;
import org.mpi_sws.jmcagentfixtures.outside.Programs;
import org.mpi_sws.jmcoutside.LambdaMaker;
import org.mpi_sws.jmcoutside.PluginLoader;
import org.mpi_sws.jmcoutside.heirs.HeirUser;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Checks of programs with classes outside the agent's packages. Run only by {@link
 * OutsideUseAgentTest}, one scenario per JVM. Output: one {@code KEY=value} line per fact, then
 * {@code DONE=1}. For each check the facts are its outcome, {@code pass} or the message of the
 * exception, and the number of executions that were started.
 */
public final class OutsideUseScenarios {

    /** The iteration budget of a check. */
    static final int BUDGET = 5;

    /** Executions started by the running check. */
    private static int started;

    /** Not instantiable. */
    private OutsideUseScenarios() {}

    /**
     * Runs one scenario.
     *
     * @param args the name of the scenario
     */
    public static void main(String[] args) {
        try {
            fact("MODE", System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY));
            switch (args[0]) {
                case "name":
                    check("FIRST", Programs::nameIsSet);
                    break;
                case "name-then-counter":
                    check("FIRST", Programs::nameIsSet);
                    check("SECOND", Programs::countsFromEleven);
                    break;
                case "limit":
                    check("FIRST", Programs::limitIsNotOne);
                    break;
                case "not-loaded":
                    check("FIRST", () -> Programs.bothReadTheSame(false));
                    break;
                case "second-execution":
                    check("FIRST", () -> Programs.bothReadTheSame(started > 1));
                    break;
                case "counter":
                    check("FIRST", Programs::countsFromEleven);
                    break;
                case "color":
                    check("FIRST", Programs::colorIsRed);
                    break;
                case "tag":
                    check("FIRST", Programs::oneTag);
                    break;
                case "tag-through-class":
                    check("FIRST", Programs::oneTagThroughTheClass);
                    break;
                case "tag-limit":
                    check("FIRST", Programs::limitOfTags);
                    break;
                case "excluded":
                    check("FIRST", Programs::nameIsSetForTheOtherReader);
                    break;
                case "unreadable":
                    fact("LOADED", loadUnreadable());
                    check("FIRST", Programs::countsFromEleven);
                    break;
                case "late":
                    late();
                    break;
                case "never-shown":
                    transformation(false);
                    break;
                case "shown":
                    transformation(true);
                    break;
                case "file-given":
                    fileGiven(OutsideUseAgentTest.NAMES, () -> {});
                    break;
                case "file-given-no-subclass":
                    fileGiven("java.lang.Object", () -> {});
                    break;
                case "loader-loads":
                    loaderLoads(OutsideUseAgentTest.NAMES, false);
                    break;
                case "loader-loads-loaded":
                    loaderLoads(OutsideUseAgentTest.NAMES, true);
                    break;
                case "loader-loads-reader":
                    loaderLoads("org.mpi_sws.jmcoutside.NameReader", false);
                    break;
                case "loader-loads-outside-loaded":
                    Class.forName("org.mpi_sws.jmcoutside.CounterCaller");
                    loaderLoads("org.mpi_sws.jmcoutside.CounterCaller", false);
                    break;
                case "loader-loads-helper":
                    loaderLoads(OutsideUseAgentTest.HELPER, false);
                    break;
                case "loader-loads-heir":
                    // The class inside is shown to the agent here, the subclass never is.
                    Class.forName(OutsideUseAgentTest.HEIRS_BASE, false, parent());
                    loaderLoads(OutsideUseAgentTest.HEIR, false);
                    check("SECOND", OutsideUseScenarios::heirIsInitialized);
                    break;
                case "loader-loads-own-helper":
                    duringATransformation(loadsOwn(), false);
                    break;
                case "loader-defines-helper":
                    duringATransformation(definesInApplication(), false);
                    break;
                case "loader-finds-with-helper":
                    fileGiven("java.lang.Object", loads(OutsideUseAgentTest.HELPER, parent()));
                    break;
                case "loader-finds-with-own-helper":
                    fileGiven("java.lang.Object", loadsOwn());
                    break;
                case "url-loader":
                    fromDirectory(urls -> new URLClassLoader(urls, parent()));
                    break;
                case "plugin":
                    fromDirectory(urls -> new PluginLoader(urls, parent()));
                    break;
                case "loader-logs":
                    duringATransformation(() -> Logging.log(), false);
                    break;
                case "loader-makes-proxy":
                    duringATransformation(
                            () -> fact("PROXY", proxy(parent()).getClass().getName()), false);
                    break;
                case "loader-makes-inside-proxy":
                    // Loaded here, so that only the class of the proxy is not shown.
                    Class<?> face = Class.forName(OutsideUseAgentTest.PACKAGE_ONLY);
                    duringATransformation(
                            () -> fact("PROXY", proxyOf(face).getClass().getName()), false);
                    break;
                case "loader-reflects":
                    duringATransformation(() -> reflectOften(), false);
                    break;
                case "loader-makes-lambda":
                    Class.forName("org.mpi_sws.jmcoutside.LambdaMaker");
                    duringATransformation(() -> hiddenClass(), false);
                    break;
                case "generated":
                    generated();
                    break;
                case "proxy":
                    proxies();
                    break;
                case "lambda":
                    check(
                            "FIRST",
                            () -> {
                                hiddenClass();
                                Programs.countsFromEleven();
                            });
                    break;
                case "unseen-then-failure":
                    unseenAndFailure(false);
                    break;
                case "call-then-unseen":
                    unseenAndFailure(true);
                    break;
                case "failed-load":
                    failedLoad(false);
                    break;
                case "failed-load-loaded":
                    failedLoad(true);
                    break;
                case "optional":
                    check(
                            "FIRST",
                            () -> {
                                Programs.countsFromEleven();
                                if (!"7".equals(callOptional("present"))) {
                                    throw new AssertionError("wrong value");
                                }
                            });
                    fact("ABSENT", callOptional("absent"));
                    break;
                default:
                    throw new IllegalArgumentException(args[0]);
            }
            fact("DONE", "1");
            System.exit(0);
        } catch (Throwable t) {
            fact("UNCAUGHT", t.getClass().getName() + ": " + t.getMessage());
            t.printStackTrace(System.out);
            System.out.flush();
            System.exit(3);
        }
    }

    /**
     * Prints a fact.
     *
     * @param key the key
     * @param value the value
     */
    private static void fact(String key, Object value) {
        System.out.println(key + "=" + String.valueOf(value).replace('\n', ' '));
        System.out.flush();
    }

    /**
     * Checks a program and prints the outcome.
     *
     * @param id the prefix of the facts
     * @param program the program
     * @throws Exception if the check cannot be set up
     */
    private static void check(String id, JmcFunctionalTestTarget.Target program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(BUDGET)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory("jmc-outside-use").toString())
                        .build();
        started = 0;
        String outcome;
        try {
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    id,
                                    () -> {
                                        started++;
                                        program.invoke();
                                    }));
            outcome = "pass";
        } catch (JmcCheckerException e) {
            outcome = e.getMessage();
        }
        fact(id, outcome);
        fact(id + "_STARTED", started);
    }

    /**
     * Loads the outside class whose class file has an unknown version.
     *
     * @return the name of the class of what the JVM threw, or {@code none}
     * @throws ClassNotFoundException if the class file is missing
     */
    private static String loadUnreadable() throws ClassNotFoundException {
        try {
            Class.forName(OutsideUseAgentTest.UNREADABLE);
            return "none";
        } catch (LinkageError e) {
            return e.getClass().getName();
        }
    }

    /**
     * An outside class reads a field through an outside subclass of the class that declares it.
     * The loader of the two outside classes defines them from bytes and has no class files of
     * them. The first check loads the reader only, the second one makes the access.
     *
     * @throws Exception if a check cannot be set up
     */
    private static void late() throws Exception {
        HandStatics.Builder sub =
                new HandStatics.Builder(
                        "org/mpi_sws/jmcoutside/LateSub",
                        Opcodes.V17,
                        "org/mpi_sws/jmcagentfixtures/outside/Names");
        HandStatics.Builder reader =
                new HandStatics.Builder(
                        "org/mpi_sws/jmcoutside/LateReader", Opcodes.V17, "java/lang/Object");
        reader.staticMethod(
                "read",
                "()Ljava/lang/String;",
                mv -> {
                    mv.visitFieldInsn(
                            Opcodes.GETSTATIC, sub.name, "NAME", "Ljava/lang/String;");
                    mv.visitInsn(Opcodes.ARETURN);
                });
        ClassLoader loader =
                new StaticsAsm.BytesLoader(
                        Map.of(sub.binary(), sub.bytes(), reader.binary(), reader.bytes()));
        check("FIRST", () -> callLate(reader.binary(), loader, false));
        check("SECOND", () -> callLate(reader.binary(), loader, true));
    }

    /**
     * Loads a class inside the packages whose transformation loads an outside class, and with it
     * the superclass {@code Names} of that class. The agent needs the common superclass of the
     * outside class and {@code Integer} for the stack frame at which two branches meet. The loader
     * has no class file of the outside class, so the agent loads the class to see what it extends.
     *
     * @param before whether the program uses {@code Names} before that
     * @throws Exception if the check cannot be set up
     */
    private static void transformation(boolean before) throws Exception {
        HandStatics.Builder low =
                new HandStatics.Builder(
                        OutsideUseAgentTest.LOW.replace('.', '/'),
                        Opcodes.V17,
                        "org/mpi_sws/jmcagentfixtures/outside/Names");
        HandStatics.Builder merging = merging();
        ClassLoader loader =
                new StaticsAsm.BytesLoader(
                        Map.of(low.binary(), low.bytes(), merging.binary(), merging.bytes()));
        checkMerging(merging.binary(), loader, before);
    }

    /**
     * A class inside the packages whose transformation needs the common superclass of the
     * outside class {@code Low} and {@code Integer}.
     */
    private static HandStatics.Builder merging() {
        HandStatics.Builder merging = new HandStatics.Builder("Merging", Opcodes.V17);
        merging.staticMethod(
                "merge",
                "(Z)V",
                mv -> {
                    Label other = new Label();
                    Label end = new Label();
                    mv.visitVarInsn(Opcodes.ILOAD, 0);
                    mv.visitJumpInsn(Opcodes.IFEQ, other);
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitTypeInsn(
                            Opcodes.CHECKCAST, OutsideUseAgentTest.LOW.replace('.', '/'));
                    mv.visitJumpInsn(Opcodes.GOTO, end);
                    mv.visitLabel(other);
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Integer");
                    mv.visitLabel(end);
                    mv.visitInsn(Opcodes.POP);
                    mv.visitInsn(Opcodes.RETURN);
                });
        return merging;
    }

    /** Checks a program that loads the class of {@link #merging}, after {@code Names} if asked. */
    private static void checkMerging(String merging, ClassLoader loader, boolean before)
            throws Exception {
        check(
                "FIRST",
                () -> {
                    if (before) {
                        Programs.bothReadTheSame(false);
                    }
                    callLate(merging, loader, false);
                    Programs.countsFromEleven();
                });
    }

    /** Defines classes from bytes and gives their class files, which a child does not. */
    private static class GivingLoader extends ClassLoader {
        private final Map<String, byte[]> classes = new HashMap<>();

        GivingLoader(ClassLoader parent, HandStatics.Builder defined) {
            super(parent);
            classes.put(defined.binary(), defined.bytes());
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] file = classes.get(name);
            if (file == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, file, 0, file.length);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            byte[] file =
                    name.endsWith(".class")
                            ? classes.get(
                                    name.substring(0, name.length() - ".class".length())
                                            .replace('/', '.'))
                            : null;
            return file == null
                    ? super.getResourceAsStream(name)
                    : new ByteArrayInputStream(file);
        }
    }

    /**
     * The transformation of {@link #transformation}, after {@code Names} is used. The loader of
     * the transformed class has no class file of {@code Low}; the parent, which defines it, does.
     *
     * @param superName the superclass of {@code Low}
     * @param first what the parent does when it is asked for the class {@code Low}
     */
    private static void fileGiven(String superName, Runnable first) throws Exception {
        HandStatics.Builder low =
                new HandStatics.Builder(
                        OutsideUseAgentTest.LOW.replace('.', '/'),
                        Opcodes.V17,
                        superName.replace('.', '/'));
        ClassLoader above =
                new GivingLoader(parent(), low) {
                    @Override
                    protected Class<?> findClass(String name) throws ClassNotFoundException {
                        if (name.equals(low.binary())) {
                            Asked.now();
                            first.run();
                        }
                        return super.findClass(name);
                    }
                };
        HandStatics.Builder merging = merging();
        checkMerging(merging.binary(), new GivingLoader(above, merging), true);
    }

    /** Its loading marks, in the log of the loaded classes, that a transformation is running. */
    static final class Asked {
        static void now() {}
    }

    /** Runs other code when it is asked for the class file of {@code Low}, and gives it. */
    private static final class LoadingLoader extends ClassLoader {
        private final HandStatics.Builder merging;
        private final byte[] mergingFile;
        private final Runnable first;

        LoadingLoader(HandStatics.Builder merging, Runnable first) {
            super(parent());
            this.merging = merging;
            this.mergingFile = merging.bytes();
            this.first = first;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!name.equals(merging.binary())) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, mergingFile, 0, mergingFile.length);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            String low = OutsideUseAgentTest.LOW.replace('.', '/');
            if (!name.equals(low + ".class")) {
                return super.getResourceAsStream(name);
            }
            Asked.now();
            first.run();
            return new ByteArrayInputStream(
                    new Source(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, low, "java/lang/Object")
                            .bytes());
        }
    }

    /**
     * A loader of the program loads a class inside its own search for a class file, which the
     * agent asks for during a transformation.
     *
     * @param loads the name of the class
     * @param before whether the program uses {@code Names} before that
     */
    private static void loaderLoads(String loads, boolean before) throws Exception {
        duringATransformation(loads(loads, parent()), before);
    }

    /**
     * A loader of the program runs code inside its own search for a class file, which the agent
     * asks for during a transformation.
     *
     * @param code the code
     * @param before whether the program uses {@code Names} before that
     */
    private static void duringATransformation(Runnable code, boolean before) throws Exception {
        HandStatics.Builder merging = merging();
        checkMerging(merging.binary(), new LoadingLoader(merging, code), before);
    }

    /** Correct: the superclass writes one, the subclass reads it; library code calls it first. */
    private static void heirIsInitialized() {
        if (HeirPrograms.after(HeirUser::callMethod) != 11) {
            throw new AssertionError("wrong value");
        }
    }

    /** The loader of the classes on the class path. */
    private static ClassLoader parent() {
        return OutsideUseScenarios.class.getClassLoader();
    }

    /** Loads a class with a loader. */
    private static Runnable loads(String name, ClassLoader loader) {
        return () -> {
            try {
                Class.forName(name, false, loader);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    /** An outside class without a use, which is not on the class path. */
    private static HandStatics.Builder made() {
        HandStatics.Builder made =
                new HandStatics.Builder(
                        OutsideUseAgentTest.GENERATED.replace('.', '/'),
                        Opcodes.V17,
                        "java/lang/Object");
        made.staticMethod(
                "read",
                "()Ljava/lang/String;",
                mv -> {
                    mv.visitLdcInsn("made");
                    mv.visitInsn(Opcodes.ARETURN);
                });
        return made;
    }

    /** Loads the class of {@link #made} with a loader of the program that gives its file. */
    private static Runnable loadsOwn() {
        HandStatics.Builder made = made();
        return loads(made.binary(), new GivingLoader(parent(), made));
    }

    /** Defines the class of {@link #made} in the loader of the class path, without a file. */
    private static Runnable definesInApplication() {
        byte[] file = made().bytes();
        boolean[] defined = new boolean[1];
        return () -> {
            if (defined[0]) {
                return;
            }
            defined[0] = true;
            try {
                MethodHandles.privateLookupIn(PluginLoader.class, MethodHandles.lookup())
                        .defineClass(file);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    /**
     * Checks a program that loads the class of {@link #merging} from a directory, which also has
     * the class file of {@code Low}.
     *
     * @param maker makes the loader for the directory
     */
    private static void fromDirectory(Function<URL[], ClassLoader> maker) throws Exception {
        HandStatics.Builder merging = merging();
        String low = OutsideUseAgentTest.LOW.replace('.', '/');
        Path dir = Files.createTempDirectory("jmc-outside-plugin");
        write(dir.resolve(merging.name + ".class"), merging.bytes());
        write(dir.resolve(low + ".class"), HandStatics.emptyClass(low));
        ClassLoader loader = maker.apply(new URL[] {dir.toUri().toURL()});
        checkMerging(merging.binary(), loader, false);
    }

    private static void write(Path file, byte[] bytes) throws Exception {
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }

    /**
     * Logs a message of a kind that nothing else here logs. This is a class of its own, so that
     * the JVM loads the class of the message for the call only.
     */
    private static final class Logging {
        static void log() {
            LogManager.getLogger("org.mpi_sws.jmcoutside.Plugin")
                    .error(new StringMapMessage().with("asked", "a class file"));
        }
    }

    /** Makes and calls a proxy, whose class the JDK generates. */
    private static Object proxy(ClassLoader loader) {
        Object proxy =
                Proxy.newProxyInstance(
                        loader, new Class<?>[] {Runnable.class}, (self, method, args) -> null);
        ((Runnable) proxy).run();
        return proxy;
    }

    /** Makes a proxy for an interface with the loader of the interface. */
    private static Object proxyOf(Class<?> face) {
        return Proxy.newProxyInstance(
                face.getClassLoader(), new Class<?>[] {face}, (self, method, args) -> null);
    }

    /** Calls a method by reflection so often that a JDK before 18 generates a class for it. */
    private static void reflectOften() {
        try {
            Method method = String.class.getMethod("isBlank");
            for (int i = 0; i < 40; i++) {
                method.invoke("text");
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Makes and calls a lambda of an outside class and prints whether its class is hidden. */
    private static void hiddenClass() {
        IntSupplier seven = LambdaMaker.make(7);
        if (seven.getAsInt() != 7) {
            throw new IllegalStateException("wrong value");
        }
        fact("HIDDEN", seven.getClass().isHidden());
    }

    /**
     * Each execution defines an outside class from bytes made in memory, with a loader of its
     * own. The fact {@code FILE} is what the loader gives as the class file.
     */
    private static void generated() throws Exception {
        HandStatics.Builder made = made();
        byte[] file = made.bytes();
        check(
                "FIRST",
                () -> {
                    ClassLoader loader = new StaticsAsm.BytesLoader(Map.of(made.binary(), file));
                    callLate(made.binary(), loader, true);
                    fact("FILE", loader.getResource(made.name + ".class"));
                    Programs.countsFromEleven();
                });
    }

    /** Each execution makes a proxy whose class is defined by a loader of its own. */
    private static void proxies() throws Exception {
        check(
                "FIRST",
                () -> {
                    ClassLoader loader = new StaticsAsm.BytesLoader(Map.of());
                    Object proxy = proxy(loader);
                    fact("OWN_LOADER", proxy.getClass().getClassLoader() == loader);
                    Programs.countsFromEleven();
                });
    }

    /**
     * A loader loads an outside class unseen in an execution that ends the check for another
     * reason: a failed assertion after it, or a refused call before it, whose exception the
     * program catches.
     *
     * @param call whether it is the refused call
     */
    private static void unseenAndFailure(boolean call) throws Exception {
        HandStatics.Builder merging = merging();
        ClassLoader loader = new LoadingLoader(merging, loadsOwn());
        check(
                "FIRST",
                () -> {
                    if (call) {
                        try {
                            JmcRefusal.refuse("the call");
                        } catch (JmcUnsupportedFeatureException e) {
                            fact("CAUGHT", e.getMessage());
                        }
                    }
                    callLate(merging.binary(), loader, false);
                    if (!call) {
                        throw new AssertionError("the program fails");
                    }
                });
    }

    /**
     * The agent loads {@code Low} during a transformation. The class implements an interface
     * inside the packages, which the JVM loads, and then an absent one, at which loading fails.
     *
     * @param before whether the interface is loaded before that
     */
    private static void failedLoad(boolean before) throws Exception {
        String face = OutsideUseAgentTest.FACE.replace('.', '/');
        byte[] faceFile =
                new Source(
                                Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                                face,
                                "java/lang/Object")
                        .bytes();
        byte[] lowFile =
                new Source(
                                Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                                OutsideUseAgentTest.LOW.replace('.', '/'),
                                "java/lang/Object",
                                face,
                                "org/example/Gone")
                        .bytes();
        HandStatics.Builder merging = merging();
        ClassLoader loader =
                new StaticsAsm.BytesLoader(
                        Map.of(
                                OutsideUseAgentTest.FACE, faceFile,
                                OutsideUseAgentTest.LOW, lowFile,
                                merging.binary(), merging.bytes()));
        if (before) {
            Class.forName(OutsideUseAgentTest.FACE, false, loader);
        }
        checkMerging(merging.binary(), loader, false);
    }

    /** Loads a class and, if asked, calls its method {@code read}, whose value is not judged. */
    private static void callLate(String reader, ClassLoader loader, boolean read) {
        try {
            Class<?> c = Class.forName(reader, true, loader);
            if (read) {
                c.getMethod("read").invoke(null);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Calls a method of the outside class that {@link OutsideUseAgentTest} writes.
     *
     * @param method the name of the method
     * @return its result as text, or the name of the class of what it threw
     */
    private static String callOptional(String method) {
        try {
            Class<?> user = Class.forName(OutsideUseAgentTest.OPTIONAL_USER);
            return String.valueOf(user.getMethod(method).invoke(null));
        } catch (InvocationTargetException e) {
            return e.getCause().getClass().getName();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
