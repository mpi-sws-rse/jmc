package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * A class of the program calls {@code poll} and {@code remove} of a {@code scala.ref.ReferenceQueue},
 * and {@code clear} and {@code enqueue} of a reference of {@code scala.ref}. With every setting of the
 * library a check refuses the call by name, before the library's own code runs. {@code get} is not
 * refused.
 */
class ScalaReferenceTest {

    private static final String OBJECT = "java/lang/Object";
    private static final String CALLER = "com/example/ReferenceCaller";
    private static final String QUEUE = ScalaClassFiles.REFERENCE_QUEUE;

    /** The trait of all references. */
    private static final String REFERENCE = "scala/ref/Reference";

    private static final List<String> CLASSES =
            List.of("scala/ref/WeakReference", "scala/ref/SoftReference", "scala/ref/PhantomReference");

    private static final String OPTION = "()Lscala/Option;";

    /** A call of the program: the class that the call names, and the method. */
    private record Call(String owner, String name, String descriptor) {
        /** The name of the method of the caller that makes the call. */
        String caller() {
            return name
                    + Type.getArgumentTypes(descriptor).length
                    + owner.substring(owner.lastIndexOf('/') + 1);
        }

        String shown() {
            return owner.replace('/', '.') + "." + name;
        }
    }

    private static final List<Call> OF_THE_QUEUE =
            List.of(
                    new Call(QUEUE, "poll", OPTION),
                    new Call(QUEUE, "remove", OPTION),
                    new Call(QUEUE, "remove", "(J)Lscala/Option;"));

    private static List<Call> ofAReference(String owner) {
        return List.of(
                new Call(owner, "clear", "()V"),
                new Call(owner, "enqueue", "()Z"),
                new Call(owner, "get", OPTION));
    }

    private static ScalaClassFiles library(String options) {
        ScalaClassFiles library = new ScalaClassFiles(options);
        ClassWriter trait =
                writer(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                        REFERENCE);
        for (Call call : ofAReference(REFERENCE)) {
            trait.visitMethod(
                            Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                            call.name(),
                            call.descriptor(),
                            null,
                            null)
                    .visitEnd();
        }
        trait.visitEnd();
        library.put(REFERENCE, trait.toByteArray());

        ClassWriter caller = writer(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, CALLER);
        OF_THE_QUEUE.forEach(call -> add(caller, call, false));
        ofAReference(REFERENCE).forEach(call -> add(caller, call, true));
        for (String name : CLASSES) {
            library.put(name, reference(name));
            ofAReference(name).forEach(call -> add(caller, call, false));
        }
        caller.visitEnd();
        library.put(CALLER, caller.toByteArray());
        return library;
    }

    private static ClassWriter writer(int access, String name, String... interfaces) {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(Opcodes.V1_8, access, name, null, OBJECT, interfaces);
        return w;
    }

    /** A reference whose methods only say that they have run. */
    private static byte[] reference(String name) {
        ClassWriter w = writer(Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, REFERENCE);
        MethodVisitor init = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, OBJECT, "<init>", "()V", false);
        end(init, Opcodes.RETURN);
        for (Call call : ofAReference(name)) {
            MethodVisitor mv =
                    w.visitMethod(
                            Opcodes.ACC_PUBLIC, call.name(), call.descriptor(), null, null);
            mv.visitCode();
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    "org/mpi_sws/jmc/agent/test/ScalaClassFiles",
                    "reached",
                    "()V",
                    false);
            switch (Type.getReturnType(call.descriptor()).getSort()) {
                case Type.VOID -> end(mv, Opcodes.RETURN);
                case Type.BOOLEAN -> {
                    mv.visitInsn(Opcodes.ICONST_1);
                    end(mv, Opcodes.IRETURN);
                }
                default -> {
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    end(mv, Opcodes.ARETURN);
                }
            }
        }
        w.visitEnd();
        return w.toByteArray();
    }

    /** Adds a static method that makes the call on its argument. */
    private static void add(ClassWriter caller, Call call, boolean onInterface) {
        MethodVisitor mv =
                caller.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                        call.caller(),
                        "(L" + call.owner() + ";)V",
                        null,
                        null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        if (Type.getArgumentTypes(call.descriptor()).length == 1) {
            mv.visitInsn(Opcodes.LCONST_1);
        }
        mv.visitMethodInsn(
                onInterface ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL,
                call.owner(),
                call.name(),
                call.descriptor(),
                onInterface);
        if (Type.getReturnType(call.descriptor()).getSize() == 1) {
            mv.visitInsn(Opcodes.POP);
        }
        end(mv, Opcodes.RETURN);
    }

    private static void end(MethodVisitor mv, int returning) {
        mv.visitInsn(returning);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static Callable<?> made(ScalaClassFiles library, Call call, Object target)
            throws Exception {
        Method method =
                library.type(CALLER).getMethod(call.caller(), library.type(call.owner()));
        return () -> method.invoke(null, target);
    }

    private static void refused(ScalaClassFiles library, Call call, Object target)
            throws Exception {
        Callable<?> made = made(library, call, target);
        int before = ScalaClassFiles.count();
        Throwable thrown = ScalaClassFiles.thrownInACheck(made);
        assertNotNull(thrown, "not refused: " + call);
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getClass(), thrown.toString());
        String message = thrown.getMessage();
        assertTrue(message.startsWith("not supported: " + call.shown() + "("), message);
        assertEquals(before, ScalaClassFiles.count(), "the library's code has run: " + call);
        made.call();
        assertEquals(before + 1, ScalaClassFiles.count(), "outside a check: " + call);
    }

    @ParameterizedTest
    @MethodSource("org.mpi_sws.jmc.agent.test.ScalaRefusalTest#settings")
    void theQueue(String options) throws Exception {
        ScalaClassFiles library = library(options);
        Object queue = library.make(QUEUE);
        for (Call call : OF_THE_QUEUE) {
            refused(library, call, queue);
        }
    }

    /** The calls name the class of the reference, or the trait. */
    @ParameterizedTest
    @MethodSource("org.mpi_sws.jmc.agent.test.ScalaRefusalTest#settings")
    void theReferences(String options) throws Exception {
        ScalaClassFiles library = library(options);
        for (String name : CLASSES) {
            Object reference = library.make(name);
            for (String owner : List.of(name, REFERENCE)) {
                for (Call call : ofAReference(owner)) {
                    if (!call.name().equals("get")) {
                        refused(library, call, reference);
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @MethodSource("org.mpi_sws.jmc.agent.test.ScalaRefusalTest#settings")
    void getIsNotRefused(String options) throws Exception {
        ScalaClassFiles library = library(options);
        for (String name : CLASSES) {
            Object reference = library.make(name);
            for (String owner : List.of(name, REFERENCE)) {
                Call get = new Call(owner, "get", OPTION);
                int before = ScalaClassFiles.count();
                assertNull(ScalaClassFiles.thrownInACheck(made(library, get, reference)));
                assertEquals(before + 1, ScalaClassFiles.count(), get.toString());
            }
        }
    }
}
