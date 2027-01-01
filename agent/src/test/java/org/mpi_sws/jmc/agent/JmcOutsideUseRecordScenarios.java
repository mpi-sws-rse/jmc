package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.agent.JmcOutsideUseScanTest.Source;
import org.mpi_sws.jmc.agent.visitors.JmcOutsideUseScan;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Shows classes to the scan of classes outside the agent's packages and prints what is recorded.
 * Run only by {@link JmcOutsideUseRecordTest}, one scenario per JVM and without the agent. Output:
 * one {@code KEY=value} line per fact, then {@code DONE=1}. The value of a fact is the refusal of
 * a running check at that point, or {@code null}, unless the scenario says otherwise.
 */
public final class JmcOutsideUseRecordScenarios {

    private static final String OBJECT = "java/lang/Object";
    private static final String READER = "outside/Reader";
    private static final String SUB = "outside/Sub";
    private static final String MID = "outside/Mid";
    private static final String OWNER = "inside/Owner";
    private static final String FACE = "inside/Face";
    private static final String INT = "I";

    private static final int CLASS = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
    private static final int INTERFACE =
            Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
    private static final int STATIC = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;

    private static final Predicate<String> INSIDE = name -> name.startsWith("inside.");

    /** Not instantiable. */
    private JmcOutsideUseRecordScenarios() {}

    /** Defines classes from bytes and gives the class files of some of them. */
    private static class Program extends ClassLoader {
        private final Map<String, byte[]> classes = new HashMap<>();
        private final Map<String, byte[]> files = new HashMap<>();

        Program(ClassLoader parent) {
            super(parent);
        }

        /** Adds a class with its class file. */
        Program with(String type, byte[] classFile) {
            files.put(type + ".class", classFile);
            return without(type, classFile);
        }

        /** Adds a class whose class file the loader does not give. */
        Program without(String type, byte[] classFile) {
            classes.put(type.replace('/', '.'), classFile);
            return this;
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            byte[] file = files.get(name);
            return file == null ? null : new ByteArrayInputStream(file);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] file = classes.get(name);
            if (file == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, file, 0, file.length);
        }

        /** Shows a class of this loader to the scan, as the agent does when it is defined. */
        void show(String type) {
            String name = type.replace('/', '.');
            JmcOutsideUseScan.check(classes.get(name).clone(), this, name, INSIDE);
        }

        Class<?> load(String type) throws ClassNotFoundException {
            return Class.forName(type.replace('/', '.'), false, this);
        }
    }

    /** A loader that throws an error when it is asked for a class file. */
    private static final class ThrowingProgram extends Program {
        ThrowingProgram() {
            super(null);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            throw new AssertionError("no class file for " + name);
        }
    }

    private static byte[] type(String name, String superName, String... interfaces) {
        return new Source(CLASS, name, superName, interfaces).bytes();
    }

    /** A class with a static field {@code value}. */
    private static byte[] withValue(String name, String superName) {
        return new Source(CLASS, name, superName).field(STATIC, "value", INT, null).bytes();
    }

    /** The class {@code outside.Reader}, which reads {@code value} through each given class. */
    private static byte[] reader(String... owners) {
        Source reader = new Source(CLASS, READER, OBJECT);
        for (String owner : owners) {
            reader.reads(owner, "value", INT);
        }
        return reader.bytes();
    }

    /** A program with {@code inside.Owner}, which declares {@code value}. */
    private static Program program() {
        return new Program(null).with(OWNER, withValue(OWNER, OBJECT));
    }

    /**
     * Runs one scenario.
     *
     * @param args the name of the scenario
     */
    public static void main(String[] args) {
        try {
            JmcRefusal.begin();
            run(args[0]);
            System.out.println("DONE=1");
            System.out.flush();
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            System.out.flush();
            System.exit(3);
        }
    }

    private static void run(String scenario) throws Exception {
        switch (scenario) {
            case "late":
                late();
                break;
            case "late-chain":
                lateChain();
                break;
            case "late-no-use":
                lateNoUse();
                break;
            case "late-parent":
                lateParent();
                break;
            case "late-two-loaders":
                lateTwoLoaders();
                break;
            case "shown-before":
                shownBefore();
                break;
            case "subclass":
                program().without(SUB, type(SUB, OWNER)).show(SUB);
                record("SUB");
                break;
            case "superclass-shown-before":
                superclassShownBefore();
                break;
            case "shown-during":
                shownDuring();
                break;
            case "members-no-use":
                withoutMembers("outside/Plain");
                break;
            case "members-use":
                withoutMembers(OWNER);
                break;
            case "members-after":
                subWithoutMembers(READER, SUB);
                break;
            case "members-before":
                subWithoutMembers(SUB, READER);
                break;
            case "garbage":
                unreadable(new byte[] {1, 2, 3});
                break;
            case "version":
                byte[] file = reader();
                // The major version is the unsigned short at offset 6.
                file[6] = 0;
                file[7] = (byte) 200;
                unreadable(file);
                break;
            case "hook-never-shown":
                hookNeverShown(OWNER, withValue(OWNER, OBJECT), type(SUB, OWNER));
                break;
            case "hook-never-shown-interface":
                hookNeverShown(
                        FACE,
                        new Source(INTERFACE, FACE, OBJECT).bytes(),
                        type(SUB, OBJECT, FACE));
                break;
            case "hook-shown":
                hookShown();
                break;
            case "hook-shown-elsewhere":
                hookShownElsewhere();
                break;
            case "hook-superclass":
                hookAbove(new Source(CLASS, READER, OBJECT), type(SUB, READER));
                break;
            case "hook-interface":
                hookAbove(new Source(INTERFACE, READER, OBJECT), type(SUB, OBJECT, READER));
                break;
            case "no-packages":
                noPackages();
                break;
            case "not-started":
                notStarted();
                break;
            case "compare-asks":
                compareAsks();
                break;
            case "compare-seen-before":
                compareSeenBefore();
                break;
            case "compare-shown":
                compareShown();
                break;
            case "compare-no-packages":
                compareNoPackages();
                break;
            case "compare-outside":
                compareOutside();
                break;
            case "compare-scanned":
                compareScanned();
                break;
            case "compare-library":
                compareLibrary();
                break;
            case "look":
                JmcRefusal.beforeTheRecordIsRead(
                        () -> JmcRefusal.classNotInstrumented("c.Broken"));
                record("LOOK");
                break;
            case "look-throws-exception":
                lookThrows(
                        () -> {
                            throw new IllegalStateException("the look");
                        });
                break;
            case "look-throws-linkage-error":
                lookThrows(
                        () -> {
                            throw new NoClassDefFoundError("the look");
                        });
                break;
            case "look-throws-other-error":
                lookThrows(
                        () -> {
                            throw new StackOverflowError("the look");
                        });
                break;
            case "look-after-call":
                refusedCall();
                record("CALL");
                JmcRefusal.beforeTheRecordIsRead(
                        () -> JmcRefusal.outsideClassLoadedUnseen("a.Outside"));
                recordBoth("LOOK");
                break;
            case "compare-fails":
                compareFails();
                break;
            case "compare-fails-at-class":
                compareFailsAtClass();
                break;
            case "compare-waited-for":
                compareWaitedFor();
                break;
            case "compare-concurrent":
                compareConcurrent();
                break;
            case "compare-unloaded":
                compareUnloaded();
                break;
            case "loader-error":
                loaderError();
                break;
            case "loader-error-superclass":
                new ThrowingProgram().without(SUB, type(SUB, OWNER)).show(SUB);
                record("SUB");
                break;
            case "precedence":
                precedence();
                break;
            case "precedence-reversed":
                JmcRefusal.classNotInstrumented("c.Broken");
                JmcRefusal.outsideClassUsesStatic("a.Outside", "b.Inside.field");
                record("BOTH");
                break;
            case "scala-on":
                Predicate<String> on = JmcOutsideUseScanTest.scope(true);
                leftAsTheyAre(on);
                readsMath("com.other.Reader", on, "PROGRAM");
                break;
            case "scala-in-part":
                Predicate<String> part = JmcOutsideUseScanTest.scope(true, "scala.concurrent.");
                leftAsTheyAre(part);
                readsMath("scala.concurrent.BlockContext", part, "EXCLUDED");
                break;
            case "scala-off":
                Predicate<String> off = JmcOutsideUseScanTest.scope(false);
                leftAsTheyAre(off);
                readsMath("com.other.Reader", off, "PROGRAM");
                readsMath("scala.concurrent.BlockContext", off, "EXCLUDED");
                break;
            default:
                throw new IllegalArgumentException(scenario);
        }
    }

    /** Prints the refusal of the running check. */
    private static void record(String key) {
        System.out.println(key + "=" + JmcRefusal.refused());
        System.out.flush();
    }

    /** Shows a class that reads an object of the Scala library. */
    private static void readsMath(String name, Predicate<String> inScope, String key) {
        Program program =
                new Program(null).with("scala/math/package$", JmcOutsideUseScanTest.mathObject());
        JmcOutsideUseScan.check(
                JmcOutsideUseScanTest.readerOfMath(name), program, name, inScope);
        record(key);
    }

    /** The first record stays, so the last fact is that of all these classes. */
    private static void leftAsTheyAre(Predicate<String> inScope) {
        for (String name : JmcOutsideUseScanTest.LEFT_AS_THEY_ARE) {
            readsMath(name, inScope, "LEFT");
        }
    }

    /**
     * Prints the refusal of the running check, and under the key with the end {@code _THROWN}
     * the message of the one that is thrown.
     */
    private static void recordBoth(String key) {
        record(key);
        String thrown = null;
        try {
            JmcRefusal.throwIfRefused();
        } catch (JmcUnsupportedFeatureException e) {
            thrown = e.getMessage();
        }
        System.out.println(key + "_THROWN=" + thrown);
    }

    /** Makes a refused call, as a program does that catches the exception. */
    private static void refusedCall() {
        try {
            JmcRefusal.refuse("the call");
        } catch (JmcUnsupportedFeatureException expected) {
            return;
        }
        throw new IllegalStateException("the call was not refused");
    }

    /** The fact {@code LOOKS} is the number of times that the look ran. */
    private static void lookThrows(Runnable look) {
        int[] looks = new int[1];
        JmcRefusal.beforeTheRecordIsRead(
                () -> {
                    looks[0]++;
                    look.run();
                });
        recordBoth("NONE");
        refusedCall();
        recordBoth("CALL");
        JmcRefusal.outsideClassUsesStatic("a.Outside", "b.Inside.field");
        recordBoth("USE");
        JmcRefusal.classNotInstrumented("c.Broken");
        recordBoth("BROKEN");
        System.out.println("LOOKS=" + looks[0]);
    }

    private static void late() {
        Program program =
                program().without(READER, reader(SUB)).without(SUB, type(SUB, OWNER));
        program.show(READER);
        record("READER");
        program.show(SUB);
        record("SUB");
    }

    private static void lateChain() {
        Program program =
                program()
                        .without(READER, reader(SUB))
                        .without(SUB, type(SUB, MID))
                        .without(MID, type(MID, OWNER));
        program.show(READER);
        record("READER");
        program.show(SUB);
        record("SUB");
        program.show(MID);
        record("MID");
    }

    /**
     * One class without the field, one that inherits a constant, and one that hides the field of
     * its superclass.
     */
    private static void lateNoUse() {
        String plain = "outside/Plain";
        String hiding = "outside/Hiding";
        String constant = "outside/Constant";
        String constants = "inside/Constants";
        Program program =
                program()
                        .with(
                                constants,
                                new Source(CLASS, constants, OBJECT)
                                        .field(STATIC | Opcodes.ACC_FINAL, "value", INT, 7)
                                        .bytes())
                        .without(READER, reader(plain, hiding, constant))
                        .without(plain, type(plain, OBJECT))
                        .without(hiding, withValue(hiding, OWNER))
                        .without(constant, type(constant, constants));
        program.show(READER);
        record("READER");
        for (String type : new String[] {plain, constant, hiding}) {
            program.show(type);
            record(type.substring("outside/".length()).toUpperCase());
        }
    }

    /** The class at which the lookup stopped is defined by the parent of the reader's loader. */
    private static void lateParent() {
        Program above = program().without(SUB, type(SUB, OWNER));
        Program child =
                new Program(above) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        InputStream own = super.getResourceAsStream(name);
                        return own != null ? own : above.getResourceAsStream(name);
                    }
                }.without(READER, reader(SUB));
        child.show(READER);
        record("READER");
        above.show(SUB);
        record("SUB");
    }

    /** An unrelated loader defines a class of the same name first. */
    private static void lateTwoLoaders() {
        Program program =
                program().without(READER, reader(SUB)).without(SUB, type(SUB, OWNER));
        Program unrelated = new Program(null).without(SUB, type(SUB, OBJECT));
        program.show(READER);
        record("READER");
        unrelated.show(SUB);
        record("UNRELATED");
        program.show(SUB);
        record("SUB");
    }

    /** A program with the interface {@code inside.Face}, which declares {@code value}. */
    private static Program programWithFace() {
        int access = STATIC | Opcodes.ACC_FINAL;
        return new Program(null)
                .with(
                        FACE,
                        new Source(INTERFACE, FACE, OBJECT)
                                .field(access, "value", INT, null)
                                .bytes());
    }

    private static void shownBefore() {
        Program program =
                programWithFace()
                        .without(READER, reader(SUB))
                        .without(SUB, type(SUB, OBJECT, FACE));
        program.show(SUB);
        record("SUB");
        program.show(READER);
        record("READER");
    }

    private static void superclassShownBefore() {
        Program program =
                programWithFace()
                        .without(READER, reader(SUB))
                        .without(SUB, type(SUB, MID))
                        .without(MID, type(MID, OBJECT, FACE));
        program.show(MID);
        program.show(READER);
        record("READER");
        program.show(SUB);
        record("SUB");
    }

    /** The loader defines one missing class while it is asked for the class file of another. */
    private static void shownDuring() {
        String face = "outside/Face";
        Program program =
                new Program(null) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        if (name.equals(MID + ".class")) {
                            show(face);
                            record("DURING");
                        }
                        return super.getResourceAsStream(name);
                    }
                }.without(READER, reader(SUB))
                        .with(SUB, type(SUB, MID, face))
                        .without(
                                face,
                                new Source(INTERFACE, face, OBJECT, "inside/Gone").bytes());
        program.show(READER);
        record("READER");
    }

    /**
     * Cuts a class file off where the number of its fields should stand. The fact {@code MEMBERS}
     * tells whether ASM can read the members of the class; the constants must be readable.
     */
    private static byte[] cutOff(byte[] whole) {
        // Access flags, class, superclass and the number of interfaces, which is zero.
        byte[] cut = Arrays.copyOf(whole, new ClassReader(whole).header + 8);
        ClassReader constants = new ClassReader(cut);
        String members;
        try {
            constants.accept(new ClassNode(), ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
            members = "readable";
        } catch (RuntimeException e) {
            members = "unreadable";
        }
        System.out.println("MEMBERS=" + members);
        return cut;
    }

    /** Shows a reader without readable members. */
    private static void withoutMembers(String owner) {
        String plain = "outside/Plain";
        program()
                .with(plain, withValue(plain, OBJECT))
                .without(READER, cutOff(reader(owner)))
                .show(READER);
        record("READER");
    }

    /**
     * Shows a readable reader and, without readable members, the class that it names. That class
     * extends no class inside; this can be read, but not that it has no such field itself.
     */
    private static void subWithoutMembers(String first, String second) {
        Program program =
                program()
                        .without(READER, reader(SUB))
                        .without(SUB, cutOff(type(SUB, OBJECT)));
        for (String type : new String[] {first, second}) {
            program.show(type);
            record(type.substring("outside/".length()).toUpperCase());
        }
    }

    private static void unreadable(byte[] classFile) {
        program().without(READER, classFile).show(READER);
        record("READER");
    }

    private static void hookNeverShown(String above, byte[] aboveFile, byte[] below)
            throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Program program = new Program(null).with(above, aboveFile).with(SUB, below);
        JmcOutsideUseScan.check(program.load(SUB));
        record("HOOK");
    }

    private static void hookShownElsewhere() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        JmcOutsideUseScan.shownInside(program(), "inside.Owner");
        JmcOutsideUseScan.check(program().with(SUB, type(SUB, OWNER)).load(SUB));
        record("HOOK");
    }

    /** {@code Owner} has no static state here, so its subclass is supported. */
    private static void hookShown() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Program program =
                new Program(null)
                        .with(OWNER, type(OWNER, OBJECT))
                        .with(SUB, type(SUB, OWNER));
        JmcOutsideUseScan.shownInside(program, "inside.Owner");
        JmcOutsideUseScan.check(program.load(SUB));
        record("HOOK");
        JmcOutsideUseScan.checkLoadedBefore(program.load(SUB));
        record("BEFORE_SUB");
        JmcOutsideUseScan.checkLoadedBefore(program.load(OWNER));
        record("BEFORE_OWNER");
        JmcOutsideUseScan.checkLoadedBefore(program().load(OWNER));
        record("BEFORE_OTHER");
    }

    private static void hookAbove(Source reader, byte[] below) throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Program program =
                program()
                        .with(READER, reader.reads(OWNER, "value", INT).bytes())
                        .with(SUB, below);
        JmcOutsideUseScan.check(program.load(SUB));
        record("HOOK");
    }

    private static void noPackages() throws Exception {
        JmcOutsideUseScan.start(INSIDE, false);
        String plain = "inside/Plain";
        Program program =
                program()
                        .with(plain, type(plain, OBJECT))
                        .with(READER, reader(OWNER))
                        .with(SUB, type(SUB, plain));
        JmcOutsideUseScan.checkLoadedBefore(program.load(OWNER));
        JmcOutsideUseScan.check(program.load(OWNER));
        JmcOutsideUseScan.check(program.load(SUB));
        record("INSIDE");
        JmcOutsideUseScan.checkLoadedBefore(program.load(READER));
        record("READER");
    }

    private static void notStarted() throws Exception {
        Program program = program().with(READER, reader(OWNER));
        for (String type : new String[] {OWNER, READER}) {
            JmcOutsideUseScan.check(program.load(type));
            JmcOutsideUseScan.checkLoadedBefore(program.load(type));
        }
        record("LOADED");
    }

    /** Compares the given classes as the ones that the JVM has loaded. */
    private static void compare(Class<?>... loaded) {
        JmcOutsideUseScan.noteLoad();
        JmcOutsideUseScan.checkLoaded(() -> loaded);
    }

    /** Whether a comparison lists the loaded classes; {@code asked} counts the lists. */
    private static boolean lists(Supplier<Class<?>[]> loaded, int[] asked) {
        int before = asked[0];
        JmcOutsideUseScan.checkLoaded(loaded);
        return asked[0] > before;
    }

    /**
     * Compares until no class is loaded in between any more, which the first calls themselves
     * do. Gives whether each of 100 comparisons has listed the loaded classes.
     */
    private static boolean alwaysLists(Supplier<Class<?>[]> loaded, int[] asked) {
        for (int i = 0; i < 100; i++) {
            if (!lists(loaded, asked)) {
                return false;
            }
        }
        return true;
    }

    /** Each fact is whether a comparison has listed the loaded classes. */
    private static void compareAsks() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        int[] asked = new int[1];
        boolean[] notes = new boolean[1];
        Supplier<Class<?>[]> none =
                () -> {
                    asked[0]++;
                    if (notes[0]) {
                        JmcOutsideUseScan.noteLoad();
                    }
                    return new Class<?>[0];
                };
        final boolean first = lists(none, asked);
        final boolean noLoad = alwaysLists(none, asked);
        JmcOutsideUseScan.noteLoad();
        final boolean noted = lists(none, asked);
        alwaysLists(none, asked);
        program().load(OWNER);
        final boolean loaded = lists(none, asked);
        alwaysLists(none, asked);
        notes[0] = true;
        JmcOutsideUseScan.noteLoad();
        lists(none, asked);
        notes[0] = false;
        final boolean during = lists(none, asked);
        System.out.println("FIRST=" + first);
        System.out.println("NO_LOAD=" + noLoad);
        System.out.println("NOTED=" + noted);
        System.out.println("LOADED=" + loaded);
        System.out.println("DURING=" + during);
    }

    private static void compareSeenBefore() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Class<?> before = program().load(OWNER);
        JmcOutsideUseScan.seenBefore(new Class<?>[] {before});
        compare(before);
        record("BEFORE");
        compare(before, program().load(OWNER));
        record("AFTER");
    }

    private static void compareShown() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Program program = program();
        JmcOutsideUseScan.shownInside(program, "inside.Owner");
        compare(program.load(OWNER), Object.class, int[].class);
        record("SHOWN");
        compare(program().load(OWNER));
        record("NOT_SHOWN");
    }

    private static void compareNoPackages() throws Exception {
        JmcOutsideUseScan.start(INSIDE, false);
        compare(program().load(OWNER));
        record("INSIDE");
        compare(new Program(null).without(SUB, type(SUB, OBJECT)).load(SUB));
        record("OUTSIDE");
    }

    /** An outside class without a use, which the scan has not seen. */
    private static Class<?> unseen() throws Exception {
        return new Program(null).without(READER, type(READER, OBJECT)).load(READER);
    }

    /** One load is noted. The loaded classes can be listed at the last reading only. */
    private static void compareFails() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Class<?> unseen = unseen();
        JmcOutsideUseScan.noteLoad();
        JmcOutsideUseScan.checkLoaded(
                () -> {
                    throw new IllegalStateException("no list");
                });
        record("EXCEPTION");
        JmcOutsideUseScan.checkLoaded(
                () -> {
                    throw new NoClassDefFoundError("no list");
                });
        record("LINKAGE_ERROR");
        JmcOutsideUseScan.checkLoaded(
                () -> {
                    throw new OutOfMemoryError("no list");
                });
        record("OTHER_ERROR");
        JmcOutsideUseScan.checkLoaded(() -> new Class<?>[] {unseen});
        record("AGAIN");
    }

    /** The question whether the class is inside the packages fails the first time. */
    private static void compareFailsAtClass() throws Exception {
        Class<?> unseen = unseen();
        boolean[] failed = new boolean[1];
        JmcOutsideUseScan.start(
                name -> {
                    if (name.equals(unseen.getName()) && !failed[0]) {
                        failed[0] = true;
                        throw new OutOfMemoryError("no answer");
                    }
                    return INSIDE.test(name);
                },
                true);
        compare(unseen);
        if (!failed[0]) {
            throw new IllegalStateException("the comparison did not ask");
        }
        record("FAILED");
        compare(unseen);
        record("AGAIN");
    }

    /**
     * A reader of a child loader names a field through {@code NameHeir}, a class of the class
     * path that inherits it. The child does not ask its parent for class files, so the lookup
     * stops at that class. The fact {@code ASKED_FIRST} is whether the lookup has asked the
     * child, and {@code ASKED} how often the comparison has.
     */
    private static void compareWaitedFor() throws Exception {
        Predicate<String> inside = name -> name.startsWith("org.mpi_sws.jmcagentfixtures.");
        JmcOutsideUseScan.start(inside, true);
        ClassLoader application = ClassLoader.getSystemClassLoader();
        compare(Class.forName("org.mpi_sws.jmcoutside.CounterCaller", false, application));
        record("NOT_WAITED_FOR");

        int[] asked = new int[1];
        Program child =
                new Program(application) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        asked[0]++;
                        return super.getResourceAsStream(name);
                    }
                };
        String heir = "org/mpi_sws/jmcoutside/NameHeir";
        byte[] reader =
                new Source(CLASS, READER, OBJECT)
                        .reads(heir, "NAME", "Ljava/lang/String;")
                        .bytes();
        JmcOutsideUseScan.check(reader, child, READER.replace('/', '.'), inside);
        record("READER");
        int before = asked[0];
        System.out.println("ASKED_FIRST=" + (before > 0));
        compare(Class.forName(heir.replace('/', '.'), false, application));
        record("HEIR");
        System.out.println("ASKED=" + (asked[0] - before));
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The first thread is held while it lists the loaded classes. It goes on when the second
     * thread has read the records, or after two seconds if that one waits for the first.
     */
    private static void compareConcurrent() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Class<?> unseen = unseen();
        CountDownLatch listing = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        JmcRefusal.beforeTheRecordIsRead(
                () ->
                        JmcOutsideUseScan.checkLoaded(
                                () -> {
                                    listing.countDown();
                                    await(goOn);
                                    return new Class<?>[] {unseen};
                                }));
        JmcOutsideUseScan.noteLoad();
        Thread first = new Thread(() -> JmcRefusal.refused());
        first.start();
        await(listing);
        Thread second = new Thread(() -> record("SECOND"));
        second.start();
        second.join(2000);
        goOn.countDown();
        first.join();
        second.join();
        record("LATER");
    }

    /** Compares a class that was shown, and gives its loader. */
    private static WeakReference<ClassLoader> comparedOnce() throws Exception {
        Program program = program();
        JmcOutsideUseScan.shownInside(program, "inside.Owner");
        compare(program.load(OWNER));
        return new WeakReference<>(program);
    }

    /** The fact {@code UNLOADED} is whether the loader of a compared class is collected. */
    private static void compareUnloaded() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        WeakReference<ClassLoader> loader = comparedOnce();
        record("COMPARED");
        for (int i = 0; i < 100 && loader.get() != null; i++) {
            System.gc();
            Thread.sleep(20);
        }
        System.out.println("UNLOADED=" + (loader.get() == null));
    }

    /** The fact {@code ASKED} is the number of class files that the loader was asked for. */
    private static void compareOutside() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        int[] asked = new int[1];
        Program program =
                new Program(null) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        asked[0]++;
                        return super.getResourceAsStream(name);
                    }
                }.with(OWNER, withValue(OWNER, OBJECT)).with(READER, reader(OWNER));
        Class<?> reader = program.load(READER);
        compare(reader);
        record("COMPARED");
        System.out.println("ASKED=" + asked[0]);
    }

    /** Two classes that use nothing; the loader gives the class file of the first one only. */
    private static void compareScanned() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Program program =
                new Program(null).with(SUB, type(SUB, OBJECT)).without(MID, type(MID, OBJECT));
        for (String type : new String[] {SUB, MID}) {
            JmcOutsideUseScan.check(program.load(type));
            compare(program.load(type));
            record(type.substring("outside/".length()).toUpperCase());
        }
    }

    private static void compareLibrary() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        String library = "org/apache/logging/log4j/Unseen";
        String similar = "org/apache/logging/log4jx/Unseen";
        Program program =
                new Program(null)
                        .with(library, type(library, OBJECT))
                        .with(similar, type(similar, OBJECT));
        compare(program.load(library));
        record("LIBRARY");
        compare(program.load(similar));
        record("SIMILAR");
    }

    private static void loaderError() throws Exception {
        JmcOutsideUseScan.start(INSIDE, true);
        Program outside = new ThrowingProgram().without(READER, reader(SUB));
        outside.show(READER);
        JmcOutsideUseScan.check(outside.load(READER));
        JmcOutsideUseScan.checkLoadedBefore(outside.load(READER));
        record("OUTSIDE");
        new ThrowingProgram().without(READER, reader(OWNER)).show(READER);
        record("INSIDE");
    }

    private static void precedence() {
        try {
            JmcRefusal.refuse("the call");
        } catch (JmcUnsupportedFeatureException expected) {
            record("CALL");
        }
        JmcRefusal.outsideClassUsesStatic("a.Outside", "b.Inside.field");
        JmcRefusal.outsideClassUsesStatic("a.Second", "b.Inside.field");
        record("USE");
        JmcRefusal.classNotInstrumented("c.Broken");
        record("BOTH");
        try {
            JmcRefusal.throwIfRefused();
        } catch (JmcUnsupportedFeatureException e) {
            System.out.println("THROWN=" + e.getMessage());
        }
        JmcRefusal.end();
        record("ENDED");
        JmcRefusal.begin();
        record("NEXT");
    }
}
