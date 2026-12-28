package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.agent.JmcOutsideUseScanTest.Source;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmcagentfixtures.outside.Programs;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;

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
                    fileGiven();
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
    private static final class GivingLoader extends ClassLoader {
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
     */
    private static void fileGiven() throws Exception {
        HandStatics.Builder low =
                new HandStatics.Builder(
                        OutsideUseAgentTest.LOW.replace('.', '/'),
                        Opcodes.V17,
                        OutsideUseAgentTest.NAMES.replace('.', '/'));
        ClassLoader above =
                new GivingLoader(OutsideUseScenarios.class.getClassLoader(), low);
        HandStatics.Builder merging = merging();
        checkMerging(merging.binary(), new GivingLoader(above, merging), true);
    }

    /** Loads another class when it is asked for the class file of {@code Low}, and gives it. */
    private static final class LoadingLoader extends ClassLoader {
        private final HandStatics.Builder merging;
        private final byte[] mergingFile;
        private final String loads;

        LoadingLoader(HandStatics.Builder merging, String loads) {
            super(OutsideUseScenarios.class.getClassLoader());
            this.merging = merging;
            this.mergingFile = merging.bytes();
            this.loads = loads;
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
            try {
                Class.forName(loads, false, getParent());
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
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
        HandStatics.Builder merging = merging();
        checkMerging(merging.binary(), new LoadingLoader(merging, loads), before);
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
