package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.visitors.JmcOutsideUseScan;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The search for a use of a managed static field in a class outside the agent's packages. The
 * classes are written by hand and are only read: the loader of these tests fails if it is asked to
 * load one. The packages of the agent are {@code inside}; the class that is searched is {@code
 * outside.Reader}.
 *
 * <p>A field counts if the agent moves the initialization of the class that declares it. In a
 * plain JVM the access of the outside class initializes that class; after the move it does not.
 *
 * <p>What the scan records is the subject of {@link JmcOutsideUseRecordTest}. The search alone
 * records nothing and keeps nothing but the class files it has read, by loader; every test here
 * has loaders of its own.
 */
class JmcOutsideUseScanTest {

    private static final String OBJECT = "java/lang/Object";
    private static final String READER = "outside/Reader";
    private static final String OWNER = "inside/Owner";
    private static final String INT = "I";
    private static final String STRING = "Ljava/lang/String;";

    private static final int CLASS = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
    private static final int INTERFACE =
            Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
    private static final int INSTANCE = Opcodes.ACC_PUBLIC;
    private static final int STATIC = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
    private static final int STATIC_FINAL = STATIC | Opcodes.ACC_FINAL;

    private static final Predicate<String> INSIDE = name -> name.startsWith("inside.");

    /** Serves class files as resources and loads no class. */
    private static class Files extends ClassLoader {
        private final Map<String, byte[]> files = new HashMap<>();

        Files() {
            super(null);
        }

        Files with(String type, byte[] classFile) {
            files.put(type + ".class", classFile);
            return this;
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            byte[] file = files.get(name);
            if (file != null) {
                return new ByteArrayInputStream(file);
            }
            return name.startsWith("java/") ? super.getResourceAsStream(name) : null;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) {
            throw new AssertionError("asked to load " + name);
        }
    }

    /** A class file in the making. */
    static final class Source {
        private final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        private int methods;

        Source(int access, String name, String superName, String... interfaces) {
            writer.visit(Opcodes.V17, access, name, null, superName, interfaces);
        }

        Source field(int access, String name, String descriptor, Object constant) {
            writer.visitField(access, name, descriptor, null, constant).visitEnd();
            return this;
        }

        Source method(int access, String name, String descriptor) {
            MethodVisitor mv = writer.visitMethod(access, name, descriptor, null, null);
            mv.visitCode();
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            return this;
        }

        Source annotation(String descriptor) {
            writer.visitAnnotation(descriptor, true).visitEnd();
            return this;
        }

        /** Adds a method with one read of a static field. */
        Source reads(String owner, String name, String descriptor) {
            MethodVisitor mv = start();
            mv.visitFieldInsn(Opcodes.GETSTATIC, owner, name, descriptor);
            mv.visitInsn(Type.getType(descriptor).getSize() == 2 ? Opcodes.POP2 : Opcodes.POP);
            return end(mv);
        }

        /** Adds a method that stores zero in a static field of type {@code int}. */
        Source writesInt(String owner, String name) {
            MethodVisitor mv = start();
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, name, INT);
            return end(mv);
        }

        /** Adds a method that reads an instance field of type {@code int} of a new object. */
        Source readsInstanceInt(String owner, String name) {
            MethodVisitor mv = start();
            mv.visitTypeInsn(Opcodes.NEW, owner);
            mv.visitInsn(Opcodes.DUP);
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, owner, "<init>", "()V", false);
            mv.visitFieldInsn(Opcodes.GETFIELD, owner, name, INT);
            mv.visitInsn(Opcodes.POP);
            return end(mv);
        }

        /** Adds a method that loads a constant. */
        Source loads(Object constant) {
            MethodVisitor mv = start();
            mv.visitLdcInsn(constant);
            boolean wide = constant instanceof Long || constant instanceof Double;
            mv.visitInsn(wide ? Opcodes.POP2 : Opcodes.POP);
            return end(mv);
        }

        /** Adds a method that calls a static method without arguments and result. */
        Source calls(String owner, String name) {
            MethodVisitor mv = start();
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, name, "()V", false);
            return end(mv);
        }

        private MethodVisitor start() {
            MethodVisitor mv = writer.visitMethod(STATIC, "m" + methods++, "()V", null, null);
            mv.visitCode();
            return mv;
        }

        private Source end(MethodVisitor mv) {
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            return this;
        }

        byte[] bytes() {
            writer.visitEnd();
            return writer.toByteArray();
        }
    }

    private static Source type(String name, String superName, String... interfaces) {
        return new Source(CLASS, name, superName, interfaces);
    }

    private static Source reader() {
        return type(READER, OBJECT);
    }

    private static String find(Source reader, ClassLoader loader) {
        return JmcOutsideUseScan.find(reader.bytes(), loader, INSIDE);
    }

    /** What is found if {@code outside.Reader} reads {@code Owner.value} of type {@code int}. */
    private static String findRead(Source owner) {
        return find(reader().reads(OWNER, "value", INT), new Files().with(OWNER, owner.bytes()));
    }

    @Test
    void aStaticFieldOfAClassInsideIsFoundAndNamedWithDots() {
        assertEquals(
                "inside.Owner.value",
                findRead(type(OWNER, OBJECT).field(STATIC, "value", INT, null)));

        String nested = "inside/deep/Owner$Nested";
        byte[] file = type(nested, OBJECT).field(STATIC, "A_b$c", INT, null).bytes();
        Files files = new Files().with(nested, file);
        assertEquals(
                "inside.deep.Owner$Nested.A_b$c",
                find(reader().reads(nested, "A_b$c", INT), files));
    }

    /** {@code static final String NAME = new String("set")} is assigned by the initializer. */
    @Test
    void aFinalFieldWithoutAConstantValueIsFound() {
        assertEquals(
                "inside.Owner.NAME",
                find(
                        reader().reads(OWNER, "NAME", STRING),
                        new Files()
                                .with(
                                        OWNER,
                                        type(OWNER, OBJECT)
                                                .field(STATIC_FINAL, "NAME", STRING, null)
                                                .bytes())));
    }

    /** The initializer that runs at a later use would overwrite what the outside class stored. */
    @Test
    void aStoreIsFound() {
        assertEquals(
                "inside.Owner.value",
                find(
                        reader().writesInt(OWNER, "value"),
                        new Files()
                                .with(
                                        OWNER,
                                        type(OWNER, OBJECT)
                                                .field(STATIC, "value", INT, null)
                                                .bytes())));
    }

    /** The object exists, so a constructor has run, and with it the initializer. */
    @Test
    void anInstanceFieldIsNotFound() {
        assertNull(
                find(
                        reader().readsInstanceInt(OWNER, "value"),
                        new Files()
                                .with(
                                        OWNER,
                                        type(OWNER, OBJECT)
                                                .field(INSTANCE, "value", INT, null)
                                                .bytes())));
    }

    /** The JVM gives such a field its value itself, and nothing changes it. */
    @Test
    void aFinalFieldWithAConstantValueIsNotFound() {
        assertNull(findRead(type(OWNER, OBJECT).field(STATIC_FINAL, "value", INT, 7)));
    }

    /**
     * The JVM also gives a static field that is not final the value of its {@code ConstantValue}
     * attribute, but once per JVM. The program can change the field, and the outside class would
     * then see what the execution before has left.
     */
    @Test
    void aFieldWithAConstantValueThatIsNotFinalIsFound() {
        assertEquals(
                "inside.Owner.value",
                findRead(type(OWNER, OBJECT).field(STATIC, "value", INT, 7)));
    }

    /** The JVM initializes an enum at the access, as in a plain JVM. */
    @Test
    void anEnumConstantIsNotFound() {
        String color = "inside/Color";
        int constant = STATIC_FINAL | Opcodes.ACC_ENUM;
        byte[] file =
                new Source(
                                CLASS | Opcodes.ACC_FINAL | Opcodes.ACC_ENUM,
                                color,
                                "java/lang/Enum")
                        .field(constant, "RED", "Linside/Color;", null)
                        .bytes();
        assertNull(
                find(
                        reader().reads(color, "RED", "Linside/Color;"),
                        new Files().with(color, file)));
    }

    /**
     * The JVM initializes an interface at the access of a field that is not constant, but once:
     * its object keeps what the execution before has done to it.
     */
    @Test
    void aFieldOfAnInterfaceIsFound() {
        assertEquals(
                "inside.Owner.value",
                findRead(
                        new Source(INTERFACE, OWNER, OBJECT)
                                .field(STATIC_FINAL, "value", INT, null)));
    }

    /** The JVM gives the field its value itself; the agent does not count it either. */
    @Test
    void aConstantOfAnInterfaceIsNotFound() {
        assertNull(
                findRead(
                        new Source(INTERFACE, OWNER, OBJECT)
                                .field(STATIC_FINAL, "value", INT, 7)));
    }

    /** The annotation excludes an interface as it excludes a class. */
    @Test
    void aFieldOfAnIgnoredInterfaceIsNotFound() {
        assertNull(
                findRead(
                        new Source(INTERFACE, OWNER, OBJECT)
                                .annotation(
                                        "Lorg/mpi_sws/jmc/annotations/JmcIgnoreInstrumentation;")
                                .field(STATIC_FINAL, "value", INT, null)));
    }

    /** The interface is not in the packages of the agent, also if a class inside inherits it. */
    @Test
    void aFieldOfAnInterfaceOutsideIsNotFound() {
        String constants = "outside/Constants";
        Files files =
                new Files()
                        .with(
                                constants,
                                new Source(INTERFACE, constants, OBJECT)
                                        .field(STATIC_FINAL, "value", INT, null)
                                        .bytes())
                        .with(OWNER, type(OWNER, OBJECT, constants).bytes());
        assertNull(find(reader().reads(constants, "value", INT), files));
        assertNull(find(reader().reads(OWNER, "value", INT), files));
    }

    /**
     * The reference names a class inside, or an interface below the one that declares the field;
     * the answer names the interface that declares it.
     */
    @Test
    void aFieldThatAClassInsideInheritsFromAnInterfaceIsFound() {
        String constants = "inside/Constants";
        String below = "inside/Below";
        Files files =
                new Files()
                        .with(
                                constants,
                                new Source(INTERFACE, constants, OBJECT)
                                        .field(STATIC_FINAL, "value", INT, null)
                                        .bytes())
                        .with(below, new Source(INTERFACE, below, OBJECT, constants).bytes())
                        .with(OWNER, type(OWNER, OBJECT, below).bytes());
        assertEquals("inside.Constants.value", find(reader().reads(OWNER, "value", INT), files));
        assertEquals("inside.Constants.value", find(reader().reads(below, "value", INT), files));
    }

    @Test
    void aFieldOfAClassWithAFinalizerIsNotFound() {
        assertNull(
                findRead(
                        type(OWNER, OBJECT)
                                .field(STATIC, "value", INT, null)
                                .method(Opcodes.ACC_PROTECTED, "finalize", "()V")));
    }

    /**
     * The agent leaves a class alone only for {@code protected void finalize()} in the class
     * itself. It moves the initializer of a class with another method of that name, and of a
     * class that inherits a finalizer.
     */
    @Test
    void aFieldOfAClassWithoutAFinalizerOfItsOwnIsFound() {
        String expected = "inside.Owner.value";
        assertEquals(
                expected,
                findRead(
                        type(OWNER, OBJECT)
                                .field(STATIC, "value", INT, null)
                                .method(Opcodes.ACC_PUBLIC, "finalize", "()V")));
        assertEquals(
                expected,
                findRead(
                        type(OWNER, OBJECT)
                                .field(STATIC, "value", INT, null)
                                .method(Opcodes.ACC_PROTECTED, "finalize", "(I)V")));
        String base = "inside/Base";
        Files files =
                new Files()
                        .with(
                                base,
                                type(base, OBJECT)
                                        .method(Opcodes.ACC_PROTECTED, "finalize", "()V")
                                        .bytes())
                        .with(OWNER, type(OWNER, base).field(STATIC, "value", INT, null).bytes());
        assertEquals(expected, find(reader().reads(OWNER, "value", INT), files));
    }

    @Test
    void aFieldOfAnIgnoredClassIsNotFound() {
        assertNull(
                findRead(
                        type(OWNER, OBJECT)
                                .annotation(
                                        "Lorg/mpi_sws/jmc/annotations/JmcIgnoreInstrumentation;")
                                .field(STATIC, "value", INT, null)));
        assertEquals(
                "inside.Owner.value",
                findRead(
                        type(OWNER, OBJECT)
                                .annotation("Ljava/lang/Deprecated;")
                                .field(STATIC, "value", INT, null)));
    }

    /** The reference names the outside subclass; the JVM initializes the declaring class. */
    @Test
    void aFieldInheritedFromASuperclassInsideIsFound() {
        String near = "outside/Near";
        String far = "outside/Far";
        Files files =
                new Files()
                        .with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes())
                        .with(near, type(near, OWNER).bytes())
                        .with(far, type(far, near).bytes());
        assertEquals("inside.Owner.value", find(reader().reads(near, "value", INT), files));
        assertEquals("inside.Owner.value", find(reader().reads(far, "value", INT), files));
    }

    /** The class itself can be the outside subclass, and the reference then names it as owner. */
    @Test
    void aFieldThatTheReaderItselfInheritsIsFound() {
        byte[] self = type(READER, OWNER).reads(READER, "value", INT).bytes();
        Files files =
                new Files()
                        .with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes())
                        .with(READER, self);
        assertEquals("inside.Owner.value", JmcOutsideUseScan.find(self, files, INSIDE));
    }

    @Test
    void aConstantInheritedFromASuperclassInsideIsNotFound() {
        String sub = "outside/Sub";
        Files files =
                new Files()
                        .with(
                                OWNER,
                                type(OWNER, OBJECT).field(STATIC_FINAL, "value", INT, 7).bytes())
                        .with(sub, type(sub, OWNER).bytes());
        assertNull(find(reader().reads(sub, "value", INT), files));
    }

    /** The interface that declares the field counts, whichever class is named. */
    @Test
    void aFieldInheritedFromAnInterfaceInsideIsFound() {
        String constants = "inside/Constants";
        String sub = "outside/Sub";
        Files files =
                new Files()
                        .with(
                                constants,
                                new Source(INTERFACE, constants, OBJECT)
                                        .field(STATIC_FINAL, "value", INT, null)
                                        .bytes())
                        .with(sub, type(sub, OBJECT, constants).bytes());
        assertEquals("inside.Constants.value", find(reader().reads(sub, "value", INT), files));
    }

    /**
     * The JVM searches the interfaces of a class before its superclass: a field of the interface
     * hides that of the superclass, and one of another type does not.
     */
    @Test
    void theInterfacesAreSearchedBeforeTheSuperclass() {
        String constants = "inside/Constants";
        String sub = "outside/Sub";
        Files files =
                new Files()
                        .with(
                                OWNER,
                                type(OWNER, OBJECT)
                                        .field(STATIC, "value", INT, null)
                                        .field(STATIC, "other", INT, null)
                                        .bytes())
                        .with(
                                constants,
                                new Source(INTERFACE, constants, OBJECT)
                                        .field(STATIC_FINAL, "value", INT, null)
                                        .field(STATIC_FINAL, "other", "J", null)
                                        .bytes())
                        .with(sub, type(sub, OWNER, constants).bytes());
        assertEquals("inside.Constants.value", find(reader().reads(sub, "value", INT), files));
        assertEquals("inside.Owner.other", find(reader().reads(sub, "other", INT), files));
    }

    @Test
    void aFieldHiddenByAnOutsideSubclassIsNotFound() {
        String sub = "outside/Sub";
        Files files =
                new Files()
                        .with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes())
                        .with(sub, type(sub, OWNER).field(STATIC, "value", INT, null).bytes());
        assertNull(find(reader().reads(sub, "value", INT), files));
        assertEquals("inside.Owner.value", find(reader().reads(OWNER, "value", INT), files));
    }

    /** A class file can declare two fields with one name and different types. */
    @Test
    void theLookupUsesTheDescriptor() {
        String sub = "outside/Sub";
        Files files =
                new Files()
                        .with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes())
                        .with(sub, type(sub, OWNER).field(STATIC, "value", "J", null).bytes());
        assertEquals("inside.Owner.value", find(reader().reads(sub, "value", INT), files));
        assertNull(find(reader().reads(sub, "value", "J"), files));

        Source two =
                type(OWNER, OBJECT)
                        .field(STATIC, "value", STRING, null)
                        .field(STATIC_FINAL, "value", INT, 7);
        assertNull(findRead(two));
    }

    /** The access throws {@code NoSuchFieldError} in every mode. */
    @Test
    void aFieldThatDoesNotExistIsNotFound() {
        assertNull(findRead(type(OWNER, OBJECT).field(STATIC, "another", INT, null)));
    }

    /** The JVM initializes only the declaring class, and that one is outside. */
    @Test
    void aFieldThatAClassInsideInheritsFromOutsideIsNotFound() {
        String base = "outside/Base";
        Files files =
                new Files()
                        .with(base, type(base, OBJECT).field(STATIC, "value", INT, null).bytes())
                        .with(OWNER, type(OWNER, base).bytes());
        assertNull(find(reader().reads(OWNER, "value", INT), files));
    }

    /** Such a class is often absent on purpose, and then the access never succeeds. */
    @Test
    void anAbsentClassOutsideIsNotFound() {
        assertNull(find(reader().reads("outside/Absent", "value", INT), new Files()));

        String sub = "outside/Sub";
        Files files = new Files().with(sub, type(sub, "outside/Absent").bytes());
        assertNull(find(reader().reads(sub, "value", INT), files));
    }

    /** Without the class file it is not known that the field does not count. */
    @Test
    void anAbsentOrUnreadableClassInsideIsFound() {
        assertEquals(
                "inside.Owner.value", find(reader().reads(OWNER, "value", INT), new Files()));
        assertEquals(
                "inside.Owner.value",
                find(
                        reader().reads(OWNER, "value", INT),
                        new Files().with(OWNER, new byte[] {1, 2, 3})));

        String sub = "outside/Sub";
        Files files = new Files().with(sub, type(sub, OWNER).bytes());
        assertEquals("inside.Owner.value", find(reader().reads(sub, "value", INT), files));
    }

    /** Also if the packages of the agent are not restricted. */
    @Test
    void aFieldOfTheJdkIsNotFound() {
        byte[] reader =
                reader()
                        .reads("java/lang/System", "out", "Ljava/io/PrintStream;")
                        .reads("java/util/Locale", "ROOT", "Ljava/util/Locale;")
                        .bytes();
        assertNull(JmcOutsideUseScan.find(reader, new Files(), INSIDE));
        assertNull(JmcOutsideUseScan.find(reader, new Files(), name -> true));
    }

    /** A call of a static method runs the initializer when the method is entered. */
    @Test
    void aClassWithoutFieldReferencesUsesNothing() {
        Files files =
                new Files()
                        .with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes());
        assertNull(find(reader(), files));
        Source caller = reader().calls(OWNER, "run");
        assertNull(find(caller.loads(Type.getObjectType(OWNER)).loads("value"), files));
    }

    /** A method handle constant for the field needs no instruction that names it. */
    @Test
    void aMethodHandleConstantIsFound() {
        Files files =
                new Files()
                        .with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes());
        for (int kind : new int[] {Opcodes.H_GETSTATIC, Opcodes.H_PUTSTATIC}) {
            assertEquals(
                    "inside.Owner.value",
                    find(reader().loads(new Handle(kind, OWNER, "value", INT, false)), files));
        }
    }

    /** Constants of type long and double take two places in the pool, the second one unused. */
    @Test
    void theSearchGoesOnAfterWideConstantsAndFieldsThatDoNotCount() {
        Files files =
                new Files()
                        .with(
                                OWNER,
                                type(OWNER, OBJECT)
                                        .field(STATIC_FINAL, "constant", INT, 7)
                                        .field(INSTANCE, "instance", INT, null)
                                        .field(STATIC, "value", INT, null)
                                        .bytes());
        Source reader =
                reader()
                        .loads(1234567890123L)
                        .loads(1.25)
                        .reads("java/lang/System", "out", "Ljava/io/PrintStream;")
                        .reads("outside/Absent", "value", INT)
                        .reads(OWNER, "constant", INT)
                        .readsInstanceInt(OWNER, "instance")
                        .loads(9876543210L)
                        .reads(OWNER, "value", INT);
        assertEquals("inside.Owner.value", find(reader, files));
    }

    /** Every two loaders of this class are equal to each other. */
    private static final class EqualFiles extends Files {
        @Override
        public boolean equals(Object other) {
            return other instanceof EqualFiles;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** A class is identified by its name and the identity of its loader. */
    @Test
    void loadersThatAreEqualAreToldApart() {
        byte[] constant = type(OWNER, OBJECT).field(STATIC_FINAL, "value", INT, 7).bytes();
        byte[] variable = type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes();
        Files first = new EqualFiles().with(OWNER, constant);
        Files second = new EqualFiles().with(OWNER, variable);
        assertNull(find(reader().reads(OWNER, "value", INT), first));
        assertEquals("inside.Owner.value", find(reader().reads(OWNER, "value", INT), second));
        assertNull(find(reader().reads(OWNER, "value", INT), first));
    }

    /** A loader is code of the program; its identity methods can throw. */
    private static final class ThrowingFiles extends Files {
        @Override
        public boolean equals(Object other) {
            throw new IllegalStateException("equals");
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException("hashCode");
        }
    }

    @Test
    void theIdentityMethodsOfALoaderAreNotCalled() {
        Files files = new ThrowingFiles();
        files.with(OWNER, type(OWNER, OBJECT).field(STATIC, "value", INT, null).bytes());
        assertEquals("inside.Owner.value", find(reader().reads(OWNER, "value", INT), files));
    }

    /** The dot after the name of the package counts, and so does the beginning of the name. */
    @Test
    void onlyTheExactPackagesOfTheLibrariesOfTheAgentAreItsLibraries() {
        for (String name :
                new String[] {
                    "org.apache.logging.log4j.Logger",
                    "org.apache.logging.log4j.core.X",
                    "org.objectweb.asm.ClassReader",
                    "org.objectweb.asm.tree.X"
                }) {
            assertTrue(JmcOutsideUseScan.isAgentLibrary(name), name);
        }
        for (String name :
                new String[] {
                    "org.apache.logging.log4jx.Reader",
                    "org.apache.logging.log4j2.Reader",
                    "org.apache.logging.Reader",
                    "org.objectweb.asmuser.Reader",
                    "org.objectweb.Reader",
                    "com.example.org.objectweb.asm.Reader",
                    "org.apache.logging.log4j",
                    "org.objectweb.asm"
                }) {
            assertFalse(JmcOutsideUseScan.isAgentLibrary(name), name);
        }
    }

    @Test
    void classesOfTheJdkAndOfJmcAreLeftOut() {
        ClassLoader program = new Files();
        assertTrue(JmcOutsideUseScan.isLeftOut(null, "java.lang.String"));
        assertTrue(JmcOutsideUseScan.isLeftOut(null, "outside.Reader"));
        assertTrue(
                JmcOutsideUseScan.isLeftOut(ClassLoader.getPlatformClassLoader(), "java.sql.Date"));
        assertTrue(JmcOutsideUseScan.isLeftOut(program, "org.mpi_sws.jmc.runtime.X"));
        assertTrue(JmcOutsideUseScan.isLeftOut(program, "org.mpi_sws.jmc.agent.visitors.X"));

        assertFalse(JmcOutsideUseScan.isLeftOut(program, "org.mpi_sws.jmc.test.X"));
        assertFalse(JmcOutsideUseScan.isLeftOut(program, "org.mpi_sws.jmc.programs.X"));
        assertFalse(JmcOutsideUseScan.isLeftOut(program, "org.mpi_sws.jmcother.X"));
        assertFalse(JmcOutsideUseScan.isLeftOut(program, "outside.Reader"));
        assertFalse(
                JmcOutsideUseScan.isLeftOut(ClassLoader.getSystemClassLoader(), "outside.Reader"));
    }

    /**
     * The classes of the Scala library that JMC leaves as they are with every setting: they do not
     * need the fields that they read.
     */
    static final List<String> LEFT_AS_THEY_ARE =
            List.of(
                    "scala.concurrent.impl.ExecutionContextImpl$",
                    "scala.concurrent.impl.ExecutionContextImpl$DefaultThreadFactory",
                    "scala.concurrent.impl.ExecutionContextImpl$DefaultThreadFactory$$anon$1",
                    "scala.concurrent.BlockContext$",
                    "scala.concurrent.BlockContext$DefaultBlockContext$",
                    "scala.Symbol",
                    "scala.Symbol$",
                    "scala.UniquenessCache",
                    "scala.runtime.SymbolLiteral");

    /** The scope of the agent for a program in {@code com.example}. */
    static Predicate<String> scope(boolean scalaLibrary, String... excluded) {
        JmcMatcher matcher =
                new JmcMatcher(List.of("com.example"), List.of(excluded), scalaLibrary);
        return name -> matcher.matches(name, null);
    }

    private static final String MATH = "scala/math/package$";
    private static final String MATH_TYPE = "Lscala/math/package$;";

    /** The class file of an object of the library. */
    static byte[] mathObject() {
        return type(MATH, OBJECT).field(STATIC_FINAL, "MODULE$", MATH_TYPE, null).bytes();
    }

    /** The class file of a class that reads the object. */
    static byte[] readerOfMath(String name) {
        return type(name.replace('.', '/'), OBJECT).reads(MATH, "MODULE$", MATH_TYPE).bytes();
    }

    @Test
    void theClassesOfScalaThatAreLeftAsTheyAreAreLeftOut() {
        for (String name : LEFT_AS_THEY_ARE) {
            assertTrue(JmcOutsideUseScan.isLeftOut(new Files(), name), name);
        }
    }

    /** Neither a class of the program nor another class of the library, whatever its name begins with. */
    @Test
    void otherClassesThatUseTheLibraryAreNotLeftOut() {
        for (String name :
                new String[] {
                    "com.other.Reader",
                    "com.other.scala.concurrent.BlockContext$",
                    "scala.collection.immutable.List",
                    "scala.concurrent.BlockContext",
                    "scala.concurrent.BlockContext$Other",
                    "scala.concurrent.impl.ExecutionContextImpl",
                    "scala.concurrent.impl.ExecutionContextImpl$$anon$3",
                    "scala.concurrent.impl.ExecutionContextImpl$DefaultThreadFactoryOther",
                    "scala.SymbolX",
                    "scala.Symbol$X",
                    "scala.UniquenessCacheX",
                    "scala.UniquenessCache$X",
                    "scala.runtime.SymbolLiteralX",
                    "com.other.scala.Symbol"
                }) {
            assertFalse(JmcOutsideUseScan.isLeftOut(new Files(), name), name);
        }
    }

    /** An object of the library is managed only if the library is instrumented. */
    @Test
    void aReadOfAnObjectOfTheLibraryIsFoundOnlyIfTheLibraryIsInScope() {
        Files files = new Files().with(MATH, mathObject());
        byte[] reader = readerOfMath("com.other.Reader");
        assertEquals(
                "scala.math.package$.MODULE$",
                JmcOutsideUseScan.find(reader, files, scope(true)));
        assertNull(JmcOutsideUseScan.find(reader, files, scope(false)));
        assertNull(JmcOutsideUseScan.find(reader, files, scope(true, "scala.")));
    }
}
