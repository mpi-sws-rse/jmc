package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmcagentfixtures.outside.Programs;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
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
                    mv.visitTypeInsn(Opcodes.CHECKCAST, low.name);
                    mv.visitJumpInsn(Opcodes.GOTO, end);
                    mv.visitLabel(other);
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Integer");
                    mv.visitLabel(end);
                    mv.visitInsn(Opcodes.POP);
                    mv.visitInsn(Opcodes.RETURN);
                });
        ClassLoader loader =
                new StaticsAsm.BytesLoader(
                        Map.of(low.binary(), low.bytes(), merging.binary(), merging.bytes()));
        check(
                "FIRST",
                () -> {
                    if (before) {
                        Programs.bothReadTheSame(false);
                    }
                    callLate(merging.binary(), loader, false);
                    Programs.countsFromEleven();
                });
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
