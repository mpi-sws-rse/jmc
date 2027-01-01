package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.agent.JmcOutsideUseScanTest.Source;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmcagentfixtures.heirs.HeirPrograms;
import org.mpi_sws.jmcoutside.heirs.HeirUser;
import org.mpi_sws.jmcoutside.heirs.KeptUser;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntSupplier;

/**
 * Programs with a subclass outside the agent's packages of a class inside them, or with an outside
 * class that uses one inside by reflection or a handle. Run only by {@link OutsideHeirAgentTest},
 * one scenario per JVM. Output: one {@code KEY=value} line per fact, then
 * {@code DONE=1}. For each check the facts are its outcome, {@code pass} or the message of the
 * exception; the number of executions that were started; and the different values that the
 * executions gave, see {@link HeirPrograms#after}.
 */
public final class OutsideHeirScenarios {

    /** The iteration budget of a check. */
    static final int BUDGET = 5;

    /** In place of a strategy: the program runs once, without a check. */
    static final String JAVA = "java";

    /** The outside class of the scenarios that write their class files. */
    static final String HAND_HEIR = "org.mpi_sws.jmcoutside.HandHeir";

    /** An outside class between {@link #HAND_HEIR} and the class inside. */
    static final String HAND_MIDDLE = "org.mpi_sws.jmcoutside.HandMiddle";

    /** The class inside the packages of the scenarios that write their class files. */
    static final String BARE = "org.mpi_sws.jmcagentfixtures.hand.Bare";

    /** Another class inside the packages, below {@link #BARE}. */
    static final String NEAR = "org.mpi_sws.jmcagentfixtures.hand.Near";

    /** The beginning of the names of the outside classes in a long chain. */
    static final String CHAIN = "org.mpi_sws.jmcoutside.Chain";

    /** The number of superclasses that the agent looks at. */
    static final int LIMIT = 255;

    private static final String BASE = "org.mpi_sws.jmcagentfixtures.heirs.Base";

    private static final int CLASS = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
    private static final int STATIC = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
    private static final int STATIC_FINAL = STATIC | Opcodes.ACC_FINAL;
    private static final String OBJECT = "java.lang.Object";
    private static final String OBJECT_TYPE = "Ljava/lang/Object;";

    /** Executions started by the running check. */
    private static int started;

    /** Not instantiable. */
    private OutsideHeirScenarios() {}

    /**
     * Runs one scenario.
     *
     * @param args the name of the scenario, and the strategy or {@link #JAVA}
     */
    public static void main(String[] args) {
        try {
            fact("MODE", System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY));
            switch (args[0]) {
                case "decide":
                    decide();
                    break;
                case "loaded-first":
                    Class.forName("org.mpi_sws.jmcoutside.heirs.Heir", false, parent());
                    check("FIRST", args[1], HeirUser::callInside);
                    break;
                case "checks-before-and-after":
                    check("FIRST", args[1], HeirUser::callInside);
                    check("SECOND", args[1], HeirUser::callMethod);
                    check("THIRD", args[1], HeirUser::callInside);
                    break;
                default:
                    IntSupplier use = use(args[0]);
                    if (args[1].equals(JAVA)) {
                        fact("JAVA", HeirPrograms.after(use));
                        break;
                    }
                    check("FIRST", args[1], use);
                    check("SECOND", args[1], use);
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

    /** The first use in a program, by the name of the program. */
    private static IntSupplier use(String program) throws Exception {
        switch (program) {
            case "library-field":
                return HeirUser::readField;
            case "library-call":
                return HeirUser::callMethod;
            case "library-creation":
                return HeirUser::create;
            case "library-reference":
                return HeirUser::callReference;
            case "instrumented-creation":
                return HeirPrograms::create;
            case "plain-creation":
                return HeirUser::createPlain;
            case "plain-call":
                return HeirUser::callPlain;
            case "eager-creation":
                return HeirUser::createEager;
            case "constants":
                return HeirUser::createConstant;
            case "interface":
                return HeirUser::readNumbers;
            case "enum":
                return HeirUser::useShade;
            case "inside":
                return HeirUser::callInside;
            case "below-middle":
                return HeirUser::callLow;
            case "below-middle-with-state":
                return HeirUser::callLowPlain;
            case "stateless-base":
                return HeirUser::readCount;
            case "stateless-base-changed":
                return HeirUser::countOn;
            case "stateless-base-writing":
                return HeirUser::callWriting;
            case "bare-with-file":
                return handMade(
                        new Loader()
                                .with(BARE, plain(BARE, OBJECT))
                                .with(HAND_HEIR, heirOf(BARE)));
            case "bare-without-file":
                return handMade(
                        new Loader()
                                .with(BARE, plain(BARE, OBJECT))
                                .without(BARE)
                                .with(HAND_HEIR, heirOf(BARE)));
            case "middle-without-file":
                return handMade(
                        new Loader()
                                .with(HAND_MIDDLE, plain(HAND_MIDDLE, BASE))
                                .without(HAND_MIDDLE)
                                .with(HAND_HEIR, heirOf(HAND_MIDDLE)));
            case "finalizer-base":
                return HeirUser::callFinalizerHeir;
            case "finalizer-below-base":
                return HeirUser::callLowFinalizerHeir;
            case "ignored-base":
                return HeirUser::callIgnoredHeir;
            case "ignored-below-base":
                return HeirUser::callLowIgnoredHeir;
            case "argument":
                return HeirUser::createArgued;
            case "field-of-finalizer-class":
                return HeirUser::readFinalizerField;
            case "field-of-ignored-class":
                return HeirUser::readIgnoredField;
            case "reflected-method":
                return KeptUser::invokeMethod;
            case "reflected-constructor":
                return KeptUser::newInstance;
            case "method-handle":
                return KeptUser::invokeHandle;
            case "reflected-read":
                return KeptUser::getField;
            case "reflected-write":
                return KeptUser::setField;
            case "getter-handle":
                return KeptUser::getByHandle;
            case "variable-handle":
                return KeptUser::getByVarHandle;
            case "class-by-name":
                return KeptUser::forName;
            default:
                throw new IllegalArgumentException(program);
        }
    }

    /** Calls the method {@code six} of the outside class of a loader; its first use. */
    private static IntSupplier handMade(ClassLoader loader) {
        return () -> {
            try {
                Method six = Class.forName(HAND_HEIR, true, loader).getMethod("six");
                return (Integer) six.invoke(null);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        };
    }

    /** An outside class with a static field, which nothing uses, and the method {@code six}. */
    private static byte[] heirOf(String superName) {
        HandStatics.Builder heir =
                new HandStatics.Builder(slashes(HAND_HEIR), Opcodes.V17, slashes(superName));
        heir.field(STATIC, "state", "I", null);
        heir.staticMethod(
                "six",
                "()I",
                mv -> {
                    mv.visitIntInsn(Opcodes.BIPUSH, 6);
                    mv.visitInsn(Opcodes.IRETURN);
                });
        return heir.bytes();
    }

    /** A class without static state. */
    private static byte[] plain(String name, String superName) {
        return new HandStatics.Builder(slashes(name), Opcodes.V17, slashes(superName)).bytes();
    }

    private static String slashes(String name) {
        return name.replace('.', '/');
    }

    /** The loader of the classes on the class path. */
    private static ClassLoader parent() {
        return OutsideHeirScenarios.class.getClassLoader();
    }

    /** Defines classes from bytes and gives the class files of all but the hidden ones. */
    private static final class Loader extends ClassLoader {
        private final Map<String, byte[]> classes = new HashMap<>();
        private final Set<String> hidden = new HashSet<>();

        Loader() {
            super(parent());
        }

        Loader with(String name, byte[] classFile) {
            classes.put(name, classFile);
            return this;
        }

        Loader without(String name) {
            hidden.add(name);
            return this;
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
        public InputStream getResourceAsStream(String resource) {
            if (resource.endsWith(".class")) {
                int end = resource.length() - ".class".length();
                String name = resource.substring(0, end).replace('/', '.');
                if (classes.containsKey(name)) {
                    return hidden.contains(name)
                            ? null
                            : new ByteArrayInputStream(classes.get(name));
                }
            }
            return super.getResourceAsStream(resource);
        }
    }

    private static void fact(String key, Object value) {
        System.out.println(key + "=" + String.valueOf(value).replace('\n', ' '));
        System.out.flush();
    }

    /**
     * Checks the program with a given first use and prints the outcome.
     *
     * @param id the prefix of the facts
     * @param strategy the name of the strategy
     * @param use the first use
     * @throws Exception if the check cannot be set up
     */
    private static void check(String id, String strategy, IntSupplier use) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(BUDGET)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory("jmc-outside-heir").toString())
                        .build();
        started = 0;
        Set<Integer> values = new TreeSet<>();
        String outcome;
        try {
            new JmcModelChecker(config)
                    .check(
                            new JmcFunctionalTestTarget(
                                    id,
                                    () -> {
                                        started++;
                                        values.add(HeirPrograms.after(use));
                                    }));
            outcome = "pass";
        } catch (JmcCheckerException e) {
            outcome = e.getMessage();
        }
        fact(id, outcome);
        fact(id + "_STARTED", started);
        fact(id + "_VALUES", values);
    }

    /**
     * Shows class files to the transformer, without loading a class, and prints for each the
     * refusal that it records, or {@code null}. The record is cleared before each.
     *
     * @throws Exception if the record cannot be cleared
     */
    private static void decide() throws Exception {
        // The subclass varies, which decides nothing; the class inside has an initializer.
        decide("NO_MEMBER", heir(), stateful());
        decide("INSTANCE_FIELD", heir().field(Opcodes.ACC_PUBLIC, "f", "I", null), stateful());
        decide("CONSTANT_INT", heir().field(STATIC_FINAL, "f", "I", 5), stateful());
        decide("PLAIN_FIELD", heir().field(STATIC, "f", "I", null), stateful());
        decide("CLINIT_ONLY", clinit(heir()), stateful());

        // The JVM loads no interface with such a superclass: only the flag is looked at here.
        int face = Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
        decide("INTERFACE", source(face, HAND_HEIR, BARE), stateful());
        decide("ENUM", source(CLASS | Opcodes.ACC_ENUM, HAND_HEIR, BARE), stateful());

        // The class inside varies.
        decide("BASE_NO_MEMBER", heir(), bareFile(base()));
        decide(
                "BASE_INSTANCE_FIELD",
                heir(),
                bareFile(base().field(Opcodes.ACC_PUBLIC, "f", "I", null)));
        decide(
                "BASE_CONSTANT_INT",
                heir(),
                bareFile(base().field(STATIC_FINAL, "f", "I", 5)));
        decide(
                "BASE_CONSTANT_STRING",
                heir(),
                bareFile(base().field(STATIC_FINAL, "f", "Ljava/lang/String;", "s")));
        decide(
                "BASE_FINAL_INT",
                heir(),
                bareFile(base().field(STATIC_FINAL, "f", "I", null)));
        decide(
                "BASE_FINAL_OBJECT",
                heir(),
                bareFile(base().field(STATIC_FINAL, "f", OBJECT_TYPE, null)));
        decide("BASE_PLAIN_FIELD", heir(), bareFile(base().field(STATIC, "f", "I", null)));
        decide("BASE_CONSTANT_NOT_FINAL", heir(), bareFile(base().field(STATIC, "f", "I", 5)));
        decide(
                "BASE_CONSTANT_THEN_PLAIN",
                heir(),
                bareFile(
                        base().field(STATIC_FINAL, "f", "I", 5).field(STATIC, "g", "I", null)));
        decide("BASE_WITHOUT_FILE", heir(), bareFile(base()).without(BARE));

        // The JVM initializes the class inside itself.
        decide("BASE_FINALIZER", heir(), bareFile(finalizer(clinit(base()))));
        decide("BASE_IGNORED", heir(), bareFile(ignored(clinit(base()))));
        // The agent takes only a protected method for a finalizer.
        decide(
                "BASE_PUBLIC_FINALIZER",
                heir(),
                bareFile(clinit(base()).method(Opcodes.ACC_PUBLIC, "finalize", "()V")));

        // Two steps up.
        decide(
                "FINALIZER_BETWEEN",
                source(CLASS, HAND_HEIR, NEAR),
                stateful().with(NEAR, finalizer(clinit(source(CLASS, NEAR, BARE))).bytes()));
        decide(
                "IGNORED_BETWEEN",
                source(CLASS, HAND_HEIR, NEAR),
                stateful().with(NEAR, ignored(clinit(source(CLASS, NEAR, BARE))).bytes()));
        decide(
                "INSIDE_BETWEEN",
                source(CLASS, HAND_HEIR, NEAR),
                stateful().with(NEAR, source(CLASS, NEAR, BARE).bytes()));
        decide(
                "OUTSIDE_BETWEEN",
                source(CLASS, HAND_HEIR, HAND_MIDDLE),
                stateful().with(HAND_MIDDLE, source(CLASS, HAND_MIDDLE, BARE).bytes()));

        // As many superclasses outside, all with a class file, as are looked at, and one more.
        decide("CHAIN_AT_LIMIT", source(CLASS, HAND_HEIR, CHAIN + 1), chain(LIMIT));
        decide("CHAIN_ABOVE_LIMIT", source(CLASS, HAND_HEIR, CHAIN + 1), chain(LIMIT + 1));

        // Which classes are outside.
        String excluded = "org.mpi_sws.jmcagentfixtures.hand.Excluded";
        String on = ",jmcManagedStatics=on";
        decide("OFF", "", HAND_HEIR, heir(), stateful());
        decide(
                "EXCLUDED",
                on + ",excludedPackages=" + excluded,
                excluded,
                source(CLASS, excluded, BARE),
                stateful());
        String tool = "org.junit.HandHeir";
        decide("TEST_TOOL", on, tool, source(CLASS, tool, BARE), stateful());
    }

    private static Source source(int access, String name, String superName) {
        return new Source(access, slashes(name), slashes(superName));
    }

    /** The outside class below {@link #BARE}, without a member. */
    private static Source heir() {
        return source(CLASS, HAND_HEIR, BARE);
    }

    /** The class {@link #BARE}, without a member. */
    private static Source base() {
        return source(CLASS, BARE, OBJECT);
    }

    private static Source clinit(Source source) {
        return source.method(Opcodes.ACC_STATIC, "<clinit>", "()V");
    }

    private static Source finalizer(Source source) {
        return source.method(Opcodes.ACC_PROTECTED, "finalize", "()V");
    }

    private static Source ignored(Source source) {
        return source.annotation("Lorg/mpi_sws/jmc/annotations/JmcIgnoreInstrumentation;");
    }

    /** A chain of outside classes; the first extends the second, and the last {@code Object}. */
    private static Loader chain(int length) {
        Loader loader = new Loader();
        for (int i = 1; i <= length; i++) {
            String above = i < length ? CHAIN + (i + 1) : OBJECT;
            loader.with(CHAIN + i, source(CLASS, CHAIN + i, above).bytes());
        }
        return loader;
    }

    private static Loader bareFile(Source bare) {
        return new Loader().with(BARE, bare.bytes());
    }

    /** A loader whose class {@link #BARE} has an initializer. */
    private static Loader stateful() {
        return bareFile(clinit(base()));
    }

    private static void decide(String key, Source heir, Loader loader) throws Exception {
        decide(key, ",jmcManagedStatics=on", HAND_HEIR, heir, loader);
    }

    private static void decide(
            String key, String options, String name, Source heir, Loader loader)
            throws Exception {
        // Read directly: the runtime gives a refusal to a running check only.
        Field field = JmcRefusal.class.getDeclaredField("OUTSIDE_USE");
        field.setAccessible(true);
        AtomicReference<?> recorded = (AtomicReference<?>) field.get(null);
        recorded.set(null);
        byte[] in = heir.bytes();
        PremainInstrumentor transformer =
                new PremainInstrumentor(new AgentArgs(ManagedStaticsSupport.SCOPE + options));
        byte[] out = transformer.transform(loader, slashes(name), null, null, in.clone());
        fact(key, recorded.get());
        fact(key + "_SAME", out == null || Arrays.equals(in, out));
    }
}
