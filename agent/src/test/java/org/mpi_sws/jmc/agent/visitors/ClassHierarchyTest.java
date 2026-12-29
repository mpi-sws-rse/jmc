package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Stack;
import java.util.Vector;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** The common superclass of two types, taken from loaded classes and class files. */
class ClassHierarchyTest {

    static class MyThread extends Thread {}

    static class YourThread extends MyThread {}

    static class MyLock extends ReentrantLock {}

    static class MyList extends CopyOnWriteArrayList<String> {}

    static class MyReadWriteLock extends ReentrantReadWriteLock {}

    static class MyVector extends Vector<String> {}

    static class HidingStack extends Stack<String> {
        int elementCount;
    }

    static class FinalizedThread extends Thread {
        @Override
        protected void finalize() {}
    }

    /** ASM's own answer, which loads the classes. */
    private static final class LoadingWriter extends ClassWriter {
        LoadingWriter() {
            super(0);
        }

        String common(String a, String b) {
            return getCommonSuperClass(a, b);
        }
    }

    private static String name(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    private static ClassHierarchy hierarchy(boolean inScope) throws IOException {
        return new ClassHierarchy(
                new ClassReader(ClassHierarchyTest.class.getName()),
                ClassHierarchyTest.class.getClassLoader(),
                n -> inScope && n.startsWith(ClassHierarchyTest.class.getName()),
                n -> null);
    }

    @Test
    void agreesWithAsmOnEveryPairOfLoadableClasses() throws IOException {
        List<Class<?>> classes =
                List.of(
                        Object.class, Number.class, Integer.class, Long.class, Comparable.class,
                        CharSequence.class, String.class, StringBuilder.class, Runnable.class,
                        Thread.class, java.util.Collection.class, java.util.List.class,
                        java.util.AbstractCollection.class, java.util.AbstractList.class,
                        java.util.ArrayList.class, java.util.LinkedList.class, java.util.Deque.class,
                        java.util.HashMap.class, java.util.LinkedHashMap.class, java.util.Map.class,
                        java.util.TreeMap.class, Throwable.class, Exception.class,
                        RuntimeException.class, IllegalStateException.class, IOException.class,
                        Error.class, AssertionError.class, Enum.class, Thread.State.class,
                        ReentrantLock.class, MyThread.class, YourThread.class, MyLock.class);
        LoadingWriter asm = new LoadingWriter();
        ClassHierarchy h = hierarchy(false);
        for (Class<?> a : classes) {
            for (Class<?> b : classes) {
                assertEquals(
                        asm.common(name(a), name(b)),
                        h.commonSuperClass(name(a), name(b)),
                        a.getName() + ", " + b.getName());
            }
        }
    }

    @Test
    void usesTheSuperclassThatTheAgentWrites() throws IOException {
        String jmcThread = "org/mpi_sws/jmc/api/util/concurrent/JmcThread";
        String jmcLock = "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantLock";
        ClassHierarchy h = hierarchy(true);
        assertEquals(jmcThread, h.commonSuperClass(name(MyThread.class), jmcThread));
        assertEquals(jmcThread, h.commonSuperClass(jmcThread, name(YourThread.class)));
        assertEquals(jmcLock, h.commonSuperClass(name(MyLock.class), jmcLock));
        String jmcList = "org/mpi_sws/jmc/api/util/concurrent/JmcCopyOnWriteArrayList";
        assertEquals(jmcList, h.commonSuperClass(name(MyList.class), jmcList));
        String jmcReadWrite = "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantReadWriteLock";
        assertEquals(
                jmcReadWrite, h.commonSuperClass(name(MyReadWriteLock.class), jmcReadWrite));
        // left as it is by the agent, because of its finalizer
        assertEquals(
                "java/lang/Thread", h.commonSuperClass(name(FinalizedThread.class), jmcThread));
    }

    /** Tells a replacement from the JDK's vector, which a class out of scope extends. */
    @Test
    void findsTheVectorOfAField() throws IOException {
        String replacements = "org/mpi_sws/jmc/api/util/concurrent/";
        ClassHierarchy h = hierarchy(true);
        assertEquals(
                replacements + "JmcVector", h.vectorOfField(name(MyVector.class), "elementCount"));
        assertEquals(
                replacements + "JmcStack", h.vectorOfField(name(HidingStack.class), "modCount"));
        assertNull(h.vectorOfField(name(HidingStack.class), "elementCount"));
        assertNull(h.vectorOfField(name(MyVector.class), "other"));
        assertNull(h.vectorOfField(name(MyList.class), "modCount"));
        assertEquals(
                "java/util/Vector",
                hierarchy(false).vectorOfField(name(MyVector.class), "elementCount"));
    }

    @Test
    void takesTheTransformedClassFromItsBytes() {
        byte[] own = emptyClass("nowhere/Own", "java/util/ArrayList");
        ClassHierarchy h = new ClassHierarchy(new ClassReader(own), null, n -> true, n -> null);
        assertEquals(
                "java/util/AbstractList", h.commonSuperClass("nowhere/Own", "java/util/Vector"));
        assertEquals("java/util/List", h.commonSuperClass("nowhere/Own", "java/util/List"));
    }

    @Test
    void anUnknownClassIsADirectSubclassOfObject() throws IOException {
        ClassHierarchy h = hierarchy(true);
        assertEquals("java/lang/Object", h.commonSuperClass("nowhere/A", "nowhere/B"));
        assertEquals("java/lang/Object", h.commonSuperClass("nowhere/A", "java/lang/Integer"));
        assertEquals("nowhere/A", h.commonSuperClass("nowhere/A", "nowhere/A"));
    }

    /** A loaded class can differ from its file, for example if it was loaded before the agent. */
    @Test
    void aLoadedClassCountsAsItIsLoaded() throws IOException {
        Map<String, Class<?>> loaded =
                Map.of(
                        MyThread.class.getName(), MyThread.class,
                        "nowhere.List", java.util.ArrayList.class);
        ClassHierarchy h =
                new ClassHierarchy(
                        new ClassReader(ClassHierarchyTest.class.getName()),
                        ClassHierarchyTest.class.getClassLoader(),
                        n -> n.startsWith(ClassHierarchyTest.class.getName()),
                        loaded::get);
        // MyThread is loaded here without the agent, so it extends Thread and not JmcThread
        assertEquals(
                "java/lang/Thread",
                h.commonSuperClass(
                        name(MyThread.class), "org/mpi_sws/jmc/api/util/concurrent/JmcThread"));
        // no class file has this name
        assertEquals(
                "java/util/AbstractList", h.commonSuperClass("nowhere/List", "java/util/Vector"));
    }

    @Test
    void aFileThatIsNoClassFileCountsAsNotFound() throws IOException {
        ClassLoader broken =
                new ClassLoader(null) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        return new ByteArrayInputStream(new byte[0]);
                    }
                };
        ClassHierarchy h =
                new ClassHierarchy(
                        new ClassReader(emptyClass("only/A", "java/lang/Object")),
                        broken, n -> true, n -> null);
        assertEquals("java/lang/Object", h.commonSuperClass("only/B", "only/C"));
    }

    /** The class files are looked up through the loader of the transformed class, and only read. */
    @Test
    void readsThroughTheGivenLoaderAndLoadsNothing() throws Exception {
        Map<String, byte[]> files =
                Map.of(
                        "only/Base.class", emptyClass("only/Base", "java/lang/Object"),
                        "only/A.class", emptyClass("only/A", "only/Base"),
                        "only/B.class", emptyClass("only/B", "only/Base"));
        ClassLoader loader =
                new ClassLoader(null) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        byte[] file = files.get(name);
                        return file == null ? null : new ByteArrayInputStream(file);
                    }

                    @Override
                    protected Class<?> findClass(String name) {
                        throw new AssertionError("loaded: " + name);
                    }
                };
        ClassHierarchy h =
                new ClassHierarchy(
                        new ClassReader(files.get("only/A.class")), loader, n -> true, n -> null);
        assertEquals("only/Base", h.commonSuperClass("only/A", "only/B"));
    }

    /** These questions are asked for every call in a method. */
    @Test
    void readsAClassFileOnce() {
        Map<String, Integer> reads = new HashMap<>();
        ClassLoader loader =
                new ClassLoader(null) {
                    @Override
                    public InputStream getResourceAsStream(String name) {
                        reads.merge(name, 1, Integer::sum);
                        return name.equals("only/Base.class")
                                ? new ByteArrayInputStream(emptyClass("only/Base", "java/lang/Object"))
                                : null;
                    }
                };
        ClassHierarchy h =
                new ClassHierarchy(
                        new ClassReader(emptyClass("only/A", "only/Base")), loader, n -> true, n -> null);
        for (int i = 0; i < 3; i++) {
            assertTrue(h.isRewritten("only/Base", "m", "()V"));
            assertTrue(h.isRewritten("only/Missing", "m", "()V"));
            h.commonSuperClass("only/Base", "only/Missing");
        }
        assertEquals(1, reads.get("only/Base.class"));
        assertEquals(1, reads.get("only/Missing.class"));
    }

    /** What the transformations share: the methods of a file of the system class loader, not that one is missing. */
    @Test
    void sharesTheMethodsOfFoundFilesOnly() throws Exception {
        var field = ClassHierarchy.class.getDeclaredField("METHODS_OF_THE_SYSTEM");
        field.setAccessible(true);
        Map<?, ?> shared = (Map<?, ?>) field.get(null);
        for (ClassLoader loader : new ClassLoader[] {null, ClassLoader.getSystemClassLoader()}) {
            for (int i = 0; i < 2; i++) {
                ClassHierarchy h =
                        new ClassHierarchy(
                                new ClassReader(emptyClass("only/A", "java/util/BitSet")),
                                loader, n -> false, n -> null);
                assertEquals("java/util/BitSet", h.declaring("only/A", "cardinality", "()I"));
                assertNull(h.declaring("only/Missing", "m", "()V"));
            }
        }
        assertTrue(shared.containsKey("java/util/BitSet"));
        assertTrue(!shared.containsKey("only/Missing"));
        assertTrue(!shared.containsKey("only/A"), "the class being transformed");

        ClassLoader own = new ClassLoader(ClassLoader.getSystemClassLoader()) {};
        ClassHierarchy h =
                new ClassHierarchy(
                        new ClassReader(emptyClass("only/A", "java/util/zip/CRC32C")), own, n -> false, n -> null);
        assertEquals("java/util/zip/CRC32C", h.declaring("only/A", "reset", "()V"));
        assertTrue(!shared.containsKey("java/util/zip/CRC32C"), "a loader of the program");
    }

    /** Out of scope and without a readable file: the class is loaded, as nothing instruments it. */
    @Test
    void aClassOutOfScopeIsLoadedIfItsFileCannotBeRead() throws IOException {
        for (boolean fails : new boolean[] {true, false}) {
            ClassLoader noFiles =
                    new ClassLoader(ClassHierarchyTest.class.getClassLoader()) {
                        @Override
                        public InputStream getResourceAsStream(String name) {
                            if (fails) {
                                throw new AssertionError(name);
                            }
                            return null;
                        }
                    };
            ClassHierarchy h =
                    new ClassHierarchy(
                            new ClassReader(emptyClass("only/A", "java/lang/Object")),
                            noFiles, n -> false, n -> null);
            assertEquals(
                    name(MyThread.class),
                    h.commonSuperClass(name(MyThread.class), name(YourThread.class)));
        }
    }

    /**
     * The whole transformer, for a class that merges two loaded classes which have no class file.
     * The JVM verifies the result, so it must have the frame with the common superclass.
     */
    @Test
    void theTransformerAsksForTheLoadedClasses() throws Exception {
        class Definer extends ClassLoader {
            Definer() {
                super(ClassHierarchyTest.class.getClassLoader());
            }

            Class<?> define(byte[] file) {
                return defineClass(null, file, 0, file.length);
            }
        }
        Definer loader = new Definer();
        Class<?>[] loaded = {
            loader.define(emptyClass("gen/Base", "java/lang/Object")),
            loader.define(emptyClass("gen/A", "gen/Base")),
            loader.define(emptyClass("gen/B", "gen/Base"))
        };
        Instrumentation jvm =
                (Instrumentation)
                        Proxy.newProxyInstance(
                                ClassHierarchyTest.class.getClassLoader(),
                                new Class<?>[] {Instrumentation.class},
                                (proxy, method, args) -> {
                                    assertEquals("getInitiatedClasses", method.getName());
                                    return args[0] == loader ? loaded : new Class<?>[0];
                                });
        byte[] transformed =
                new PremainInstrumentor(new AgentArgs("instrumentingPackages=gen."), jvm)
                        .transform(loader, "gen/Pick", null, null, pickClass());
        Class<?> pick = loader.define(transformed);
        Method m = pick.getMethod("pick", boolean.class, loaded[1], loaded[2]);
        assertEquals(loaded[0], m.getReturnType());
        assertNull(m.invoke(null, true, null, null));
    }

    /** {@code static Base pick(boolean f, A a, B b) { return f ? a : b; }} */
    private static byte[] pickClass() {
        ClassWriter w =
                new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                    @Override
                    protected String getCommonSuperClass(String a, String b) {
                        return "gen/Base";
                    }
                };
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "gen/Pick", null, "java/lang/Object", null);
        MethodVisitor m =
                w.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                        "pick", "(ZLgen/A;Lgen/B;)Lgen/Base;", null, null);
        Label other = new Label();
        Label end = new Label();
        m.visitCode();
        m.visitVarInsn(Opcodes.ILOAD, 0);
        m.visitJumpInsn(Opcodes.IFEQ, other);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitJumpInsn(Opcodes.GOTO, end);
        m.visitLabel(other);
        m.visitVarInsn(Opcodes.ALOAD, 2);
        m.visitLabel(end);
        m.visitInsn(Opcodes.ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
        w.visitEnd();
        return w.toByteArray();
    }

    private static byte[] emptyClass(String name, String superName) {
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, superName, null);
        w.visitEnd();
        return w.toByteArray();
    }
}
