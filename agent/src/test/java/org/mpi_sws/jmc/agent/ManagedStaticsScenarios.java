package org.mpi_sws.jmc.agent;

import static org.mpi_sws.jmc.agent.ManagedStaticsSupport.classFile;

import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Child-JVM scenarios for managed static initialization: reserved names through the transformer,
 * class metadata, and the agent option as seen through {@code -javaagent}. Run only by {@link
 * ManagedStaticsAgentTest}, one scenario per JVM. Output: one {@code KEY=value} line per fact,
 * then {@code DONE=1}.
 */
public final class ManagedStaticsScenarios {

    /** Binary-name prefix of the javac fixtures. */
    private static final String FX = "org.mpi_sws.jmcagentfixtures.statics.";

    /** Not instantiable. */
    private ManagedStaticsScenarios() {}

    /**
     * Runs one scenario.
     *
     * @param args the scenario name
     */
    public static void main(String[] args) {
        try {
            switch (args[0]) {
                case "reserved-on":
                    reserved(true);
                    break;
                case "reserved-off":
                    reserved(false);
                    break;
                case "metadata":
                    metadata();
                    break;
                case "agent":
                    agent();
                    break;
                case "f1-exec":
                    subclassWriteExecution();
                    break;
                case "weak":
                    weakLoaders();
                    break;
                case "tpe-sync":
                    threadPoolSubclassAtSyncPointsOnly();
                    break;
                case "pool-limit":
                    constantPoolLimit();
                    break;
                case "both-writes":
                    finalWrittenByInitializerAndElsewhere();
                    break;
                case "member-limit":
                    memberLimit();
                    break;
                case "code-limit":
                    codeLimit();
                    break;
                case "stack-limit":
                    stackLimit();
                    break;
                case "new-objects":
                    newObjects();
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
        System.out.println(key + "=" + value);
        System.out.flush();
    }

    /**
     * Prints that a transformation failed: the class and the text of what the transformer threw,
     * and the class recorded as not instrumented after it.
     *
     * @param id the prefix of the facts
     * @param t what was thrown
     */
    private static void failed(String id, Throwable t) {
        fact(id + "_THREW", t.getClass().getName());
        fact(id + "_MESSAGE", String.valueOf(t.getMessage()).replace('\n', ' '));
        fact(id + "_RECORDED", JmcRefusal.notInstrumented());
    }

    /** Prints the class recorded as not instrumented, if any. */
    private static void printRecorded() {
        fact("EMPTY", JmcRefusal.notInstrumented() == null);
        fact("NOT_INSTRUMENTED", JmcRefusal.notInstrumented());
    }

    /**
     * Calls a static method without arguments in a check of one execution. The first use of a
     * managed class in it stores the initial values and runs the initializer body.
     *
     * @param c the class
     * @param method the name of the method
     * @return the class name of what the method threw, or {@code none}
     * @throws Exception if the check fails
     */
    private static String callInACheck(Class<?> c, String method) throws Exception {
        Method m = c.getMethod(method);
        String[] cause = {"not called"};
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .strategyType("random")
                .numIterations(1)
                .seed(1L)
                .reportPath(Files.createTempDirectory("jmc-statics-check").toString())
                .build();
        new JmcModelChecker(config).check(new JmcFunctionalTestTarget(method, () -> {
            try {
                m.invoke(null);
                cause[0] = "none";
            } catch (InvocationTargetException e) {
                cause[0] = e.getCause().getClass().getName();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }));
        return cause[0];
    }

    /**
     * Makes objects whose constructor arguments contain a branch, in an enum, a class with a
     * finalizer, a class with the annotation {@code JmcIgnoreInstrumentation} and a class that is
     * instrumented in full: each in a check of three executions. Prints what the executions
     * found.
     *
     * @throws Exception if a step fails
     */
    private static void newObjects() throws Exception {
        List<String> users = new ArrayList<>(NewObjectSources.ONLY_CALLS);
        users.add(NewObjectSources.IN_FULL);
        String[] debug = {"-g", "-g:none"};
        for (int i = 0; i < debug.length; i++) {
            Map<String, byte[]> out = new HashMap<>();
            for (Map.Entry<String, byte[]> e : NewObjectSources.classes(debug[i]).entrySet()) {
                out.put(e.getKey(), ManagedStaticsSupport.on(e.getKey(), e.getValue()));
            }
            ClassLoader loader = new StaticsAsm.BytesLoader(out);
            for (String user : users) {
                String id = user.toUpperCase(java.util.Locale.ROOT) + "_" + i;
                Method run = Class.forName(NewObjectSources.PKG + user, true, loader)
                        .getMethod("run");
                List<Object> found = new ArrayList<>();
                JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(3)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory("jmc-statics-check").toString())
                        .build();
                new JmcModelChecker(config).check(new JmcFunctionalTestTarget(id, () -> {
                    try {
                        found.add(run.invoke(null));
                    } catch (InvocationTargetException e) {
                        found.add(e.getCause());
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                }));
                fact(id, found);
            }
        }
        printRecorded();
    }

    /** A loader with no behaviour. */
    static final class PlainLoader extends ClassLoader {
        /** Creates it. */
        PlainLoader() {
            super(ManagedStaticsScenarios.class.getClassLoader());
        }
    }

    /** A loader that finds the class files of given classes as resources, and defines none. */
    static final class FilesLoader extends ClassLoader {
        /** Class files by binary name. */
        private final Map<String, byte[]> classes;

        /**
         * Creates it.
         *
         * @param classes class files by binary name
         */
        FilesLoader(Map<String, byte[]> classes) {
            super(ManagedStaticsScenarios.class.getClassLoader());
            this.classes = classes;
        }

        /** {@inheritDoc} */
        @Override
        public InputStream getResourceAsStream(String name) {
            for (Map.Entry<String, byte[]> e : classes.entrySet()) {
                if (name.equals(e.getKey().replace('.', '/') + ".class")) {
                    return new ByteArrayInputStream(e.getValue());
                }
            }
            return super.getResourceAsStream(name);
        }
    }

    /** A loader whose identity methods throw; it counts the calls. */
    static final class HostileLoader extends ClassLoader {
        /** Calls of {@code hashCode} and {@code equals}. */
        static int calls;

        /** Creates it. */
        HostileLoader() {
            super(ManagedStaticsScenarios.class.getClassLoader());
        }

        /**
         * Defines a class from bytes.
         *
         * @param name the binary name
         * @param b the class file
         * @return the class
         */
        Class<?> define(String name, byte[] b) {
            return defineClass(name, b, 0, b.length);
        }

        /** {@inheritDoc} */
        @Override
        public int hashCode() {
            calls++;
            throw new IllegalStateException("hostile hashCode");
        }

        /** {@inheritDoc} */
        @Override
        public boolean equals(Object o) {
            calls++;
            throw new IllegalStateException("hostile equals");
        }
    }

    /** A loader that defines classes from bytes. */
    static final class DefiningLoader extends ClassLoader {
        /** Creates it. */
        DefiningLoader() {
            super(ManagedStaticsScenarios.class.getClassLoader());
        }

        /**
         * Defines a class from bytes.
         *
         * @param name the binary name
         * @param b the class file
         * @return the class
         */
        Class<?> define(String name, byte[] b) {
            return defineClass(name, b, 0, b.length);
        }
    }

    /** Method names that JMC generates, in some mode or class, by fixture id. */
    private static final String[][] RESERVED = {
        {"RES0", "$jmc$staticReset", "()V"},
        {"RES1", "$jmc$staticInitBody", "()V"},
        {"RES2", "jmcHashCode", "()I"},
        {"RES3", "jmcEquals", "(Ljava/lang/Object;)Z"},
        {"RES4", "jmcToString", "()Ljava/lang/String;"},
        {"RES5", "run1", "()V"},
        {"RES6", "jmcFinalize", "()V"},
        {"RES7", "foo$unsynchronized", "()V"},
        {"RES8", "jmcHashCode", "(I)V"},
        {"RES9", "$jmc$staticInitBody", "(I)I"},
        {"RES10", "$jmc$staticReset$0", "()V"},
        {"RES11", "$jmc$staticReset$x", "(I)V"},
        {"RES12", "$jmc$staticResetX", "()V"},
    };

    /** Names that look reserved but are not. */
    private static final String[][] ACCEPTED = {
        {"OK0", "$jmcX", "()V"},
        {"OK1", "jmc$x", "()V"},
        {"OK2", "run2", "()V"},
    };

    /**
     * Builds a class with static state and one extra static method.
     *
     * @param id the fixture id
     * @param name the method's name
     * @param desc the method's descriptor
     * @return the builder, finished
     */
    private static HandStatics.Builder withMethod(String id, String name, String desc) {
        HandStatics.Builder b = new HandStatics.Builder("Named" + id, Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        b.clinit(mv -> {
            HandStatics.putInt(mv, b.name, "x", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        org.objectweb.asm.Type ret = org.objectweb.asm.Type.getReturnType(desc);
        b.staticMethod(name, desc, mv -> {
            switch (ret.getSort()) {
                case org.objectweb.asm.Type.VOID:
                    mv.visitInsn(Opcodes.RETURN);
                    break;
                case org.objectweb.asm.Type.OBJECT:
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitInsn(Opcodes.ARETURN);
                    break;
                default:
                    mv.visitInsn(Opcodes.ICONST_0);
                    mv.visitInsn(Opcodes.IRETURN);
            }
        });
        b.staticMethod("probe", "()V", mv -> mv.visitInsn(Opcodes.RETURN));
        return b;
    }

    /**
     * A class with {@code synchronized m()} and a declared {@code m$unsynchronized()}.
     *
     * @return the builder
     */
    private static HandStatics.Builder syncCollision() {
        HandStatics.Builder b = new HandStatics.Builder("NamedSyncCollision", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        org.objectweb.asm.MethodVisitor mv = b.cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_SYNCHRONIZED, "m", "()V", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        b.staticMethod("m$unsynchronized", "()V", m -> m.visitInsn(Opcodes.RETURN));
        b.staticMethod("probe", "()V", m -> m.visitInsn(Opcodes.RETURN));
        return b;
    }

    /**
     * A class with static state that declares {@code run()} and {@code run1()}.
     *
     * @param id the fixture id
     * @param superName the internal name of the superclass
     * @return the builder
     */
    private static HandStatics.Builder withRunAndRun1(String id, String superName) {
        HandStatics.Builder b = new HandStatics.Builder(
                HandStatics.PKG + "Named" + id, Opcodes.V17, superName);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        for (String name : new String[] {"run", "run1"}) {
            org.objectweb.asm.MethodVisitor mv =
                    b.cw.visitMethod(Opcodes.ACC_PUBLIC, name, "()V", null, null);
            mv.visitCode();
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        b.staticMethod("probe", "()V", mv -> mv.visitInsn(Opcodes.RETURN));
        return b;
    }

    /**
     * A class whose initializer sets a static field, with a static getter named {@code
     * get$unsynchronized}.
     *
     * @return the builder
     */
    private static HandStatics.Builder getterNamedLikeABody() {
        HandStatics.Builder b = new HandStatics.Builder("NamedRESGET", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        b.clinit(mv -> {
            HandStatics.putInt(mv, b.name, "x", 5);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("get$unsynchronized", "x", "I");
        b.staticMethod("probe", "()V", mv -> mv.visitInsn(Opcodes.RETURN));
        return b;
    }

    /**
     * A class with an instance method named {@code $jmc$anything}.
     *
     * @return the builder
     */
    private static HandStatics.Builder instanceMethodWithPrefix() {
        HandStatics.Builder b = new HandStatics.Builder("NamedRESANY", Opcodes.V17);
        org.objectweb.asm.MethodVisitor mv =
                b.cw.visitMethod(Opcodes.ACC_PUBLIC, "$jmc$anything", "()V", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        b.staticMethod("probe", "()V", m -> m.visitInsn(Opcodes.RETURN));
        return b;
    }

    /**
     * Reserved names through the transformer, option on or off.
     *
     * @param managed the option
     * @throws Exception if a step fails
     */
    private static void reserved(boolean managed) throws Exception {
        PremainInstrumentor pi = new PremainInstrumentor(new AgentArgs(
                ManagedStaticsSupport.SCOPE + (managed ? ",jmcManagedStatics=on" : "")));
        List<HandStatics.Builder> all = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (String[] r : RESERVED) {
            all.add(withMethod(r[0], r[1], r[2]));
            ids.add(r[0]);
        }
        all.add(syncCollision());
        ids.add("RESSYNC");
        all.add(withRunAndRun1("RESRUN", "java/lang/Thread"));
        ids.add("RESRUN");
        // The superclasses declare neither run() nor run1(). They are not transformed here: the
        // transformer finds their class files through the loader.
        HandStatics.Builder threadBase = new HandStatics.Builder(
                HandStatics.PKG + "ThreadBase", Opcodes.V17, "java/lang/Thread");
        HandStatics.Builder plainBase = new HandStatics.Builder("PlainBase", Opcodes.V17);
        Map<String, byte[]> bases = new HashMap<>();
        bases.put(threadBase.binary(), threadBase.bytes());
        bases.put(plainBase.binary(), plainBase.bytes());
        all.add(withRunAndRun1("RESRUN2", threadBase.name));
        ids.add("RESRUN2");
        HandStatics.Builder noThread = withRunAndRun1("OKRUN", plainBase.name);
        noThread.clinit(mv -> {
            HandStatics.putInt(mv, noThread.name, "x", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        all.add(noThread);
        ids.add("OKRUN");
        // The class file of JmcThread is on the class path, which the loader asks as its parent.
        HandStatics.Builder jmcThread = withRunAndRun1(
                "OKJMCRUN", "org/mpi_sws/jmc/api/util/concurrent/JmcThread");
        jmcThread.clinit(mv -> {
            HandStatics.putInt(mv, jmcThread.name, "x", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        all.add(jmcThread);
        ids.add("OKJMCRUN");
        all.add(getterNamedLikeABody());
        ids.add("RESGET");
        all.add(instanceMethodWithPrefix());
        ids.add("RESANY");
        for (String[] a : ACCEPTED) {
            all.add(withMethod(a[0], a[1], a[2]));
            ids.add(a[0]);
        }
        HandStatics.Builder field = new HandStatics.Builder("NamedField", Opcodes.V17);
        field.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "$jmc$staticReset", "I", null);
        field.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "jmcHashCode", "I", null);
        field.clinit(mv -> {
            HandStatics.putInt(mv, field.name, "jmcHashCode", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        field.staticMethod("probe", "()V", mv -> mv.visitInsn(Opcodes.RETURN));
        all.add(field);
        ids.add("FIELD0");
        FilesLoader loader = new FilesLoader(bases);
        for (int i = 0; i < all.size(); i++) {
            HandStatics.Builder b = all.get(i);
            String id = ids.get(i);
            byte[] in = b.bytes();
            byte[] out;
            try {
                out = pi.transform(loader, b.name, null, null, in.clone());
            } catch (Throwable t) {
                failed(id, t);
                continue;
            }
            fact(id + "_THREW", "false");
            fact(id + "_NULL", out == null);
            if (out == null) {
                continue;
            }
            fact(id + "_SAME", Arrays.equals(in, out));
            ClassNode cn = StaticsAsm.node(out);
            fact(id + "_METHODS", StaticsAsm.methodKeys(cn));
            fact(id + "_HAS_RESET", StaticsAsm.method(cn, StaticsAsm.RESET, "()V") != null);
            String call;
            try {
                Map<String, byte[]> classes = new HashMap<>(bases);
                classes.put(b.binary(), out);
                Class<?> c = Class.forName(
                        b.binary(), false, new StaticsAsm.BytesLoader(classes));
                Method probe = c.getMethod("probe");
                probe.invoke(null);
                call = "returned";
            } catch (InvocationTargetException e) {
                call = e.getCause().getClass().getName() + ": " + String.valueOf(e.getCause().getMessage()).replace('\n', ' ');
            } catch (Throwable t) {
                call = "LOAD:" + t;
            }
            fact(id + "_CALL", call);
        }
        printRecorded();
    }

    /**
     * Prints the record of a class under a loader.
     *
     * @param id the fact prefix
     * @param loader the loader
     * @param binary the binary name
     */
    private static void printRecord(String id, ClassLoader loader, String binary) {
        JmcClassMetadata md = JmcClassMetadata.lookup(loader, binary);
        fact(id + "_PRESENT", md != null);
        if (md == null) {
            return;
        }
        fact(id + "_NAME", md.getBinaryName());
        List<String> members = new ArrayList<>();
        for (JmcClassMetadata.Member m : md.getOriginalMembers()) {
            members.add((m.method() ? "M " : "F ") + m.name() + (m.method() ? "" : ":") + m.descriptor() + "/" + m.access());
        }
        fact(id + "_MEMBERS", members);
        fact(id + "_ORIG_FINALS", new TreeSet<>(md.getOriginalFinalFields()));
        fact(id + "_EMITTED_FINALS", new TreeSet<>(md.getEmittedFinalStaticFields()));
        fact(id + "_HAS_CHANGED", md.hasChangedMembers());
        List<String> changed = new ArrayList<>();
        for (JmcClassMetadata.Member m : md.getOriginalMembers()) {
            if (md.isChangedMember(m.method(), m.name(), m.descriptor())) {
                changed.add((m.method() ? "M " : "F ") + m.name() + m.descriptor());
            }
        }
        fact(id + "_CHANGED", changed);
        fact(id + "_CLINIT_CHANGED", md.isChangedMember(true, "<clinit>", "()V"));
        fact(id + "_DECLARES_RESET", md.declaresStaticReset());
        fact(id + "_DECLARES_BODY", md.declaresStaticInitBody());
    }

    /**
     * Expected members of a received class file, in class-file order, in the printed form.
     *
     * @param in the class file
     * @return members
     */
    private static List<String> expectedMembers(byte[] in) {
        ClassNode cn = StaticsAsm.node(in);
        List<String> out = new ArrayList<>();
        for (FieldNode f : cn.fields) {
            out.add("F " + f.name + ":" + f.desc + "/" + f.access);
        }
        for (MethodNode m : cn.methods) {
            out.add("M " + m.name + m.desc + "/" + m.access);
        }
        return out;
    }

    /**
     * Expected original final fields, as keys.
     *
     * @param in the class file
     * @return keys
     */
    private static TreeSet<String> expectedFinals(byte[] in) {
        TreeSet<String> out = new TreeSet<>();
        for (FieldNode f : StaticsAsm.node(in).fields) {
            if ((f.access & Opcodes.ACC_FINAL) != 0) {
                out.add(JmcClassMetadata.key(f.name, f.desc));
            }
        }
        return out;
    }

    /**
     * Metadata through direct transformer calls.
     *
     * @throws Exception if a step fails
     */
    private static void metadata() throws Exception {
        PremainInstrumentor on = new PremainInstrumentor(new AgentArgs(ManagedStaticsSupport.SCOPE + ",jmcManagedStatics=on"));
        PremainInstrumentor off = new PremainInstrumentor(new AgentArgs(ManagedStaticsSupport.SCOPE));
        PlainLoader l1 = new PlainLoader();
        PlainLoader l2 = new PlainLoader();
        String all = FX + "AllCategories";
        byte[] allIn = classFile(all);
        on.transform(l1, all.replace('.', '/'), null, null, allIn.clone());
        printRecord("ALL", l1, all);
        fact("ALL_EXPECT_MEMBERS", expectedMembers(allIn).toString().equals(
                String.valueOf(listOrNull(l1, all))));
        fact("ALL_EXPECT_FINALS", expectedFinals(allIn));
        printRecord("ALL_L2", l2, all);
        printRecord("ALL_DOTLESS", l1, all.replace('.', '/'));

        for (String s : new String[] {"Shapes$Worker", "Shapes$Retyped", "Shapes$ConstantsOnly", "Outer$Inner", "Shapes$ResetOnly"}) {
            byte[] in = classFile(FX + s);
            on.transform(l1, (FX + s).replace('.', '/'), null, null, in.clone());
            String id = s.replace("Shapes$", "").replace("Outer$", "O_").toUpperCase();
            printRecord(id, l1, FX + s);
            fact(id + "_EXPECT_FINALS", expectedFinals(in));
        }

        HostileLoader hostile = new HostileLoader();
        HostileLoader.calls = 0;
        String plain = FX + "Shapes$Plain";
        Throwable ht = null;
        try {
            on.transform(hostile, plain.replace('.', '/'), null, null, classFile(plain));
        } catch (Throwable t) {
            ht = t;
        }
        fact("HOSTILE_THREW", ht == null ? "false" : ht.toString());
        int callsAfterTransform = HostileLoader.calls;
        Throwable lt = null;
        try {
            printRecord("HOSTILE", hostile, plain);
        } catch (Throwable t) {
            lt = t;
        }
        fact("HOSTILE_LOOKUP_THREW", lt == null ? "false" : lt.toString());
        fact("HOSTILE_CALLS_TRANSFORM", callsAfterTransform);
        fact("HOSTILE_CALLS", HostileLoader.calls);

        for (String s : new String[] {"Shapes$Color", "Shapes$WithFinalizer"}) {
            on.transform(l1, (FX + s).replace('.', '/'), null, null, classFile(FX + s));
            printRecord("UNCHANGED_" + s.substring(7).toUpperCase(), l1, FX + s);
        }
        HandStatics.Builder outside =
                new HandStatics.Builder("org/example/Outside", Opcodes.V17, "java/lang/Object");
        outside.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        outside.clinit(mv -> {
            HandStatics.putInt(mv, outside.name, "x", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        byte[] outsideIn = outside.bytes();
        fact("OUTSIDE_SAME", Arrays.equals(
                outsideIn, on.transform(l1, outside.name, null, null, outsideIn.clone())));
        printRecord("OUTSIDE", l1, outside.binary());

        PlainLoader l3 = new PlainLoader();
        off.transform(l3, all.replace('.', '/'), null, null, allIn.clone());
        printRecord("OFF", l3, all);

        // A redefinition of an already recorded class: same loader, classBeingRedefined set.
        Throwable rt = null;
        byte[] redefOut = null;
        try {
            redefOut = on.transform(l1, all.replace('.', '/'), Class.forName(all, false, ManagedStaticsScenarios.class.getClassLoader()), null, allIn.clone());
        } catch (Throwable t) {
            rt = t;
        }
        fact("REDEF_THREW", rt == null ? "false" : rt.toString());
        fact("REDEF_NULL", redefOut == null);
        printRecord("REDEF", l1, all);
        printRecorded();
    }

    /**
     * Executes, in managed outputs and in a check, the write of {@code A}'s static final through a
     * reference qualified by its subclass {@code B}: in the relocated initializer body (version
     * 61), which the first use of {@code A}, a call of {@code getX()}, runs; or in the writing
     * method (version 52). Prints what the call threw and the value of {@code A.x} afterwards,
     * which stays as the execution left it.
     *
     * @throws Exception if a step fails
     */
    private static void subclassWriteExecution() throws Exception {
        PremainInstrumentor pi = new PremainInstrumentor(new AgentArgs(ManagedStaticsSupport.SCOPE + ",jmcManagedStatics=on"));
        Object[][] cases = {{"A61", Opcodes.V17, null, 5, true}, {"CV61", Opcodes.V17, 1, 7, true}, {"CV52", Opcodes.V1_8, 1, 9, false}};
        PlainLoader recordLoader = new PlainLoader();
        for (Object[] k : cases) {
            String tag = (String) k[0];
            HandStatics.Builder[] p = HandStatics.subclassQualifiedWrite(tag, (Integer) k[1], (Integer) k[2], (Integer) k[3], (Boolean) k[4], false);
            java.util.Map<String, byte[]> m = new java.util.HashMap<>();
            m.put(p[0].binary(), pi.transform(recordLoader, p[0].name, null, null, p[0].bytes()));
            m.put(p[1].binary(), pi.transform(recordLoader, p[1].name, null, null, p[1].bytes()));
            Class<?> a = Class.forName(p[0].binary(), true, new StaticsAsm.BytesLoader(m));
            java.lang.reflect.Field x = a.getDeclaredField("x");
            x.setAccessible(true);
            fact(tag + "_FINAL", java.lang.reflect.Modifier.isFinal(x.getModifiers()));
            fact(tag + "_BEFORE", x.get(null));
            fact(tag + "_CAUSE", callInACheck(a, (Boolean) k[4] ? "getX" : "set"));
            fact(tag + "_X", x.get(null));
        }
        printRecorded();
    }

    /**
     * A direct subclass of {@code ThreadPoolExecutor} through the transformer at {@code
     * SYNC_POINTS_ONLY}, with the option off and on: prints whether each call returned an
     * instrumented class whose constructor refuses the call of the superclass's constructor.
     *
     * @throws Exception if a step fails
     */
    private static void threadPoolSubclassAtSyncPointsOnly() throws Exception {
        String pool = "org.mpi_sws.jmcagentfixtures.unmodelled.PoolSubclass";
        String[] args = {
            ManagedStaticsSupport.SCOPE + ",instrumentationLevel=sync_points_only",
            ManagedStaticsSupport.SCOPE + ",instrumentationLevel=sync_points_only,jmcManagedStatics=on",
        };
        for (int i = 0; i < args.length; i++) {
            PremainInstrumentor pi = new PremainInstrumentor(new AgentArgs(args[i]));
            byte[] in = classFile(pool);
            byte[] out;
            try {
                out = pi.transform(new PlainLoader(), pool.replace('.', '/'), null, null, in.clone());
            } catch (Throwable t) {
                failed("T" + i, t);
                continue;
            }
            fact("T" + i + "_THREW", "false");
            fact("T" + i + "_NULL", out == null);
            fact("T" + i + "_SAME", out != null && Arrays.equals(in, out));
            fact("T" + i + "_REFUSES", out != null
                    && StaticsAsm.refusesThreadPoolConstructor(StaticsAsm.node(out)));
        }
        printRecorded();
    }

    /**
     * A class with 30,000 resettable statics: valid (it loads in a plain JVM), but the managed output
     * needs a field reference per field for its reset and exceeds the constant pool. Transformed with
     * the option off first, then on; prints what each call returned or threw, and the record.
     *
     * @throws Exception if a step fails
     */
    private static void constantPoolLimit() throws Exception {
        HandStatics.Builder b = HandStatics.manyFields("Many30000", 30000);
        byte[] in = b.bytes();
        Class<?> plain = Class.forName(b.binary(), true, new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(b.binary(), in)));
        fact("PLAIN_LOADED", plain.getFields().length);
        String[] modes = {"OFF", "ON"};
        String[] args = {ManagedStaticsSupport.SCOPE, ManagedStaticsSupport.SCOPE + ",jmcManagedStatics=on"};
        for (int i = 0; i < 2; i++) {
            byte[] out;
            try {
                out = new PremainInstrumentor(new AgentArgs(args[i])).transform(new PlainLoader(), b.name, null, null, in.clone());
            } catch (Throwable t) {
                failed(modes[i], t);
                continue;
            }
            fact(modes[i] + "_THREW", "false");
            fact(modes[i] + "_NULL", out == null);
            fact(modes[i] + "_SAME", out != null && Arrays.equals(in, out));
            fact(modes[i] + "_RECORDED", JmcRefusal.notInstrumented());
        }
        printRecorded();
    }

    /** Agent arguments with the option on. */
    private static final String ON = ManagedStaticsSupport.SCOPE + ",jmcManagedStatics=on";

    /**
     * Transforms a class through the transformer and prints what came back: what it threw, or
     * whether it returned {@code null} or the input, the number of methods the returned class file
     * declares, and whether it loads and initializes in a fresh loader; in both cases the class
     * recorded as not instrumented.
     *
     * @param id the prefix of the facts
     * @param agentArgs the agent arguments
     * @param internal the internal name of the class
     * @param in the class file
     */
    private static void transformAndLoad(String id, String agentArgs, String internal, byte[] in) {
        byte[] out;
        try {
            out = new PremainInstrumentor(new AgentArgs(agentArgs)).transform(
                    new PlainLoader(), internal, null, null, in.clone());
        } catch (Throwable t) {
            failed(id, t);
            return;
        }
        fact(id + "_THREW", "false");
        fact(id + "_NULL", out == null);
        byte[] b = out == null ? in : out;
        fact(id + "_SAME", Arrays.equals(in, b));
        fact(id + "_RECORDED", JmcRefusal.notInstrumented());
        try {
            fact(id + "_METHODS", WideClasses.declaredMethodCount(b));
        } catch (Throwable t) {
            fact(id + "_METHODS", "unreadable " + t.getClass().getName());
        }
        String bin = internal.replace('/', '.');
        try {
            Class<?> c = Class.forName(bin, true,
                    new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(bin, b)));
            fact(id + "_LOAD", "ok " + c.getDeclaredMethods().length);
        } catch (Throwable t) {
            fact(id + "_LOAD", t.getClass().getName() + ": " + String.valueOf(t.getMessage()).replace('\n', ' '));
        }
    }

    /**
     * The method-count boundary with the option on: shape P (one resettable static with a constant)
     * at 65,531 and 65,532 input methods, shape C (8,001 resettable statics, chunked reset) at
     * 65,529 and 65,530; then, recorded only, shape P at 65,532 and 65,533 input methods with the
     * option off. Each input of the option-on cases first loads in a plain JVM.
     *
     * @throws Exception if a step fails
     */
    private static void memberLimit() throws Exception {
        Object[][] cases = {{"FITP", "WideP65531", 65531, 1}, {"FITC", "WideC65529", 65529, 8001},
            {"OVERP", "WideP65532", 65532, 1}, {"OVERC", "WideC65530", 65530, 8001}};
        byte[] overP = null;
        for (Object[] c : cases) {
            String id = (String) c[0];
            String internal = WideClasses.PKG + c[1];
            byte[] in = WideClasses.wide((String) c[1], (Integer) c[2], (Integer) c[3]);
            String bin = internal.replace('/', '.');
            Class<?> plain = Class.forName(bin, true,
                    new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(bin, in)));
            fact(id + "_PLAIN", plain.getDeclaredMethods().length);
            transformAndLoad(id, ON, internal, in);
            if ("OVERP".equals(id)) {
                overP = in;
            }
        }
        printRecorded();
        // Option off, recorded only: the unchanged chain adds three methods here, so it overflows from 65,533.
        transformAndLoad("OFF_OVERP", ManagedStaticsSupport.SCOPE, WideClasses.PKG + "WideP65532", overP);
        transformAndLoad("OFF_OVER3", ManagedStaticsSupport.SCOPE, WideClasses.PKG + "WideP65533",
                WideClasses.wide("WideP65533", 65533, 1));
    }

    /**
     * A class whose {@code <clinit>} writes 9,000 non-final statics (54,001 bytes of code, valid)
     * so that its instrumented copy exceeds the method code limit; transformed with the option on,
     * then off.
     *
     * @throws Exception if a step fails
     */
    private static void codeLimit() throws Exception {
        String internal = WideClasses.PKG + "LongInit";
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC
                | org.objectweb.asm.Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null);
        int n = 9000;
        for (int i = 0; i < n; i++) {
            cw.visitField(org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC,
                    "g" + i, "I", null, null).visitEnd();
        }
        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(org.objectweb.asm.Opcodes.ACC_STATIC, "<clinit>", "()V",
                null, null);
        mv.visitCode();
        for (int i = 0; i < n; i++) {
            mv.visitIntInsn(org.objectweb.asm.Opcodes.SIPUSH, 1000);
            mv.visitFieldInsn(org.objectweb.asm.Opcodes.PUTSTATIC, internal, "g" + i, "I");
        }
        mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        mv.visitMaxs(1, 0);
        mv.visitEnd();
        cw.visitEnd();
        byte[] in = cw.toByteArray();
        String bin = internal.replace('/', '.');
        Class<?> plain = Class.forName(bin, true,
                new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(bin, in)));
        fact("PLAIN_G0", plain.getField("g0").get(null));
        transformAndLoad("ON", ON, internal, in);
        printRecorded();
        transformAndLoad("OFF", ManagedStaticsSupport.SCOPE, internal, in);
    }

    /**
     * A class with a method {@code deep()} that reads a non-final static at operand-stack depth
     * 65,532 (input {@code max_stack} 65,533, valid): the read event pushes four more operands.
     * Transformed with the option on, then off.
     *
     * @throws Exception if a step fails
     */
    private static void stackLimit() throws Exception {
        String internal = WideClasses.PKG + "DeepStack";
        org.objectweb.asm.ClassWriter cw = new org.objectweb.asm.ClassWriter(0);
        cw.visit(org.objectweb.asm.Opcodes.V17, org.objectweb.asm.Opcodes.ACC_PUBLIC
                | org.objectweb.asm.Opcodes.ACC_SUPER, internal, null, "java/lang/Object", null);
        cw.visitField(org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC, "s", "I", null, null)
                .visitEnd();
        org.objectweb.asm.MethodVisitor mv = cw.visitMethod(
                org.objectweb.asm.Opcodes.ACC_PUBLIC | org.objectweb.asm.Opcodes.ACC_STATIC, "deep", "()V", null, null);
        mv.visitCode();
        mv.visitInsn(org.objectweb.asm.Opcodes.ICONST_0);
        mv.visitInsn(org.objectweb.asm.Opcodes.ICONST_0);
        int depth = 2;
        while (depth < 65532) {
            mv.visitInsn(org.objectweb.asm.Opcodes.DUP2);
            depth += 2;
        }
        mv.visitFieldInsn(org.objectweb.asm.Opcodes.GETSTATIC, internal, "s", "I");
        mv.visitInsn(org.objectweb.asm.Opcodes.RETURN);
        mv.visitMaxs(depth + 1, 0);
        mv.visitEnd();
        cw.visitEnd();
        byte[] in = cw.toByteArray();
        String bin = internal.replace('/', '.');
        Class<?> plain = Class.forName(bin, true,
                new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(bin, in)));
        fact("PLAIN_METHODS", plain.getDeclaredMethods().length);
        transformAndLoad("ON", ON, internal, in);
        printRecorded();
        transformAndLoad("OFF", ManagedStaticsSupport.SCOPE, internal, in);
    }

    /**
     * A static final written by {@code <clinit>} and by {@code set()} (version 61): in the plain JVM
     * {@code set()} throws; in the managed output the field is not final and {@code set()}'s write
     * executes, called in a check.
     *
     * @throws Exception if a step fails
     */
    private static void finalWrittenByInitializerAndElsewhere() throws Exception {
        HandStatics.Builder b = HandStatics.finalWrittenByInitializerAndElsewhere();
        byte[] in = b.bytes();
        Class<?> plain = Class.forName(b.binary(), true, new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(b.binary(), in)));
        String plainCause;
        try {
            plain.getMethod("set").invoke(null);
            plainCause = "none";
        } catch (InvocationTargetException e) {
            plainCause = e.getCause().getClass().getName();
        }
        fact("PLAIN_CAUSE", plainCause);
        fact("PLAIN_K", plain.getField("K").get(null));
        byte[] out = new PremainInstrumentor(new AgentArgs(ManagedStaticsSupport.SCOPE + ",jmcManagedStatics=on"))
                .transform(new PlainLoader(), b.name, null, null, in.clone());
        Class<?> c = Class.forName(b.binary(), true, new StaticsAsm.BytesLoader(java.util.Collections.singletonMap(b.binary(), out)));
        java.lang.reflect.Field k = c.getField("K");
        fact("MANAGED_FINAL", java.lang.reflect.Modifier.isFinal(k.getModifiers()));
        fact("MANAGED_BEFORE", k.get(null));
        fact("MANAGED_CAUSE", callInACheck(c, "set"));
        fact("MANAGED_K", k.get(null));
        printRecorded();
    }

    /**
     * Keys of the metadata map whose loader was collected and that are still in the map.
     *
     * @return their number
     * @throws Exception if the map cannot be read
     */
    private static int clearedKeys() throws Exception {
        java.lang.reflect.Field f = JmcClassMetadata.class.getDeclaredField("RECORDS");
        f.setAccessible(true);
        int n = 0;
        for (Object key : ((java.util.Map<?, ?>) f.get(null)).keySet()) {
            java.lang.reflect.Field boot = key.getClass().getDeclaredField("bootstrap");
            boot.setAccessible(true);
            if (((java.lang.ref.Reference<?>) key).get() == null && !boot.getBoolean(key)) {
                n++;
            }
        }
        return n;
    }

    /**
     * Number of loader keys in the metadata map.
     *
     * @return the size
     * @throws Exception if the map cannot be read
     */
    private static int keyCount() throws Exception {
        java.lang.reflect.Field f = JmcClassMetadata.class.getDeclaredField("RECORDS");
        f.setAccessible(true);
        return ((java.util.Map<?, ?>) f.get(null)).size();
    }

    /**
     * Records a class under a loader that becomes unreachable when this method returns.
     *
     * @param pi the transformer
     * @param name the binary name of the class
     * @return a weak reference to the loader
     * @throws Exception if a step fails
     */
    private static java.lang.ref.WeakReference<ClassLoader> victim(PremainInstrumentor pi, String name) throws Exception {
        DefiningLoader v = new DefiningLoader();
        v.define(name, pi.transform(v, name.replace('.', '/'), null, null, classFile(name)));
        fact("VICTIM_RECORDED", JmcClassMetadata.lookup(v, name) != null);
        return new java.lang.ref.WeakReference<>(v);
    }

    /**
     * A defining loader recorded by the transformer is reclaimed once unreachable, and its stale
     * entry is removed the next time a record is made; a loader kept reachable and the bootstrap
     * key keep their records.
     *
     * @throws Exception if a step fails
     */
    private static void weakLoaders() throws Exception {
        PremainInstrumentor pi = new PremainInstrumentor(new AgentArgs(ManagedStaticsSupport.SCOPE + ",jmcManagedStatics=on"));
        String ro = FX + "Shapes$ResetOnly";
        String plain = FX + "Shapes$Plain";
        DefiningLoader live = new DefiningLoader();
        live.define(ro, pi.transform(live, ro.replace('.', '/'), null, null, classFile(ro)));
        pi.transform(null, plain.replace('.', '/'), null, null, classFile(plain));
        java.lang.ref.WeakReference<ClassLoader> victim = victim(pi, ro);
        fact("KEYS_BEFORE", keyCount());
        int rounds = 0;
        while (victim.get() != null && rounds < 200) {
            System.gc();
            Thread.sleep(20);
            rounds++;
        }
        fact("COLLECTED", victim.get() == null);
        fact("GC_ROUNDS", rounds);
        fact("CLEARED_BEFORE_DRAIN", clearedKeys());
        DefiningLoader trigger = new DefiningLoader();
        pi.transform(trigger, ro.replace('.', '/'), null, null, classFile(ro));
        fact("CLEARED_AFTER_DRAIN", clearedKeys());
        fact("KEYS_AFTER", keyCount());
        fact("LIVE_PRESENT", JmcClassMetadata.lookup(live, ro) != null);
        fact("BOOT_PRESENT", JmcClassMetadata.lookup(null, plain) != null);
        fact("TRIGGER_PRESENT", JmcClassMetadata.lookup(trigger, ro) != null);
        java.lang.ref.Reference.reachabilityFence(live);
        java.lang.ref.Reference.reachabilityFence(trigger);
        printRecorded();
    }

    /**
     * The printed member list of a record, or {@code null}.
     *
     * @param loader the loader
     * @param binary the binary name
     * @return the list's string form
     */
    private static String listOrNull(ClassLoader loader, String binary) {
        JmcClassMetadata md = JmcClassMetadata.lookup(loader, binary);
        if (md == null) {
            return null;
        }
        List<String> members = new ArrayList<>();
        for (JmcClassMetadata.Member m : md.getOriginalMembers()) {
            members.add((m.method() ? "M " : "F ") + m.name() + (m.method() ? "" : ":") + m.descriptor() + "/" + m.access());
        }
        return members.toString();
    }

    /**
     * Facts of a JVM started with the agent: the published property, records of classes loaded
     * from the class path, a nested class, classes defined from bytes by a custom and a hostile
     * loader, an enum, and the generated method seen by reflection.
     *
     * @throws Exception if a step fails
     */
    private static void agent() throws Exception {
        fact("PROPERTY", System.getProperty("jmc.managedStatics"));
        ClassLoader sys = ClassLoader.getSystemClassLoader();
        Class<?> all = Class.forName(FX + "AllCategories", false, sys);
        fact("ALL_LOADER_IS_SYSTEM", all.getClassLoader() == sys);
        fact("META_CLASSPATH", JmcClassMetadata.lookup(all.getClassLoader(), FX + "AllCategories") != null);
        boolean hasReset = false;
        boolean hasLegacy = false;
        for (Method m : all.getDeclaredMethods()) {
            hasReset |= m.getName().equals(StaticsAsm.RESET);
            hasLegacy |= m.getName().startsWith("$staticInit");
        }
        fact("HAS_RESET", hasReset);
        fact("HAS_LEGACY", hasLegacy);
        Class<?> inner = Class.forName(FX + "Outer$Inner", false, sys);
        fact("META_NESTED", JmcClassMetadata.lookup(inner.getClassLoader(), FX + "Outer$Inner") != null);
        Class<?> color = Class.forName(FX + "Shapes$Color", false, sys);
        fact("META_ENUM", JmcClassMetadata.lookup(color.getClassLoader(), FX + "Shapes$Color") != null);

        DefiningLoader custom = new DefiningLoader();
        String ro = FX + "Shapes$ResetOnly";
        Class<?> roc = custom.define(ro, classFile(ro));
        fact("CUSTOM_DEFINED_BY_CUSTOM", roc.getClassLoader() == custom);
        fact("META_CUSTOM", JmcClassMetadata.lookup(custom, ro) != null);
        fact("META_CUSTOM_UNDER_SYSTEM", JmcClassMetadata.lookup(sys, ro) != null);
        boolean customReset = false;
        for (Method m : roc.getDeclaredMethods()) {
            customReset |= m.getName().equals(StaticsAsm.RESET);
        }
        fact("CUSTOM_HAS_RESET", customReset);

        HostileLoader hostile = new HostileLoader();
        HostileLoader.calls = 0;
        String plain = FX + "Shapes$Plain";
        hostile.define(plain, classFile(plain));
        fact("HOSTILE_CALLS_DEFINE", HostileLoader.calls);
        Throwable lt = null;
        boolean present = false;
        try {
            present = JmcClassMetadata.lookup(hostile, plain) != null;
        } catch (Throwable t) {
            lt = t;
        }
        fact("META_HOSTILE", present);
        fact("HOSTILE_LOOKUP_THREW", lt == null ? "false" : lt.toString());
        fact("HOSTILE_CALLS", HostileLoader.calls);
        printRecorded();
    }
}
