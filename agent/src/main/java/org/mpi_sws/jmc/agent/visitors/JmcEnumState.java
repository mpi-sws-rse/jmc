package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Adds a call at every access to state of an enum constant that can change, so that a check
 * in which such state is used ends as not supported and names the enum and the field.
 *
 * <p>An enum constant is one object for the whole JVM: it is not created again in every
 * execution, and the agent does not set its fields again. What one execution writes to a field
 * of a constant, or to an object that the constant holds, the next execution reads. The state of
 * a constant that can change is an instance field of an enum inside the instrumented packages
 * that is not final, or a final one that holds an object that can change. A final field of a
 * primitive type, of {@code String}, of a class that wraps a primitive type, of an enum or of
 * one of some classes of the JDK whose objects cannot change is never such state; for a final
 * field of another type the runtime looks at the object ({@code JmcRefusal.enumStateRead}),
 * except for the JDK's types for threads, locks, atomic values, executors and concurrent
 * collections and its vector and stack, whose objects are always state.
 * The class of a constant with a body counts as an enum: a class inside the instrumented
 * packages whose superclass is an enum.
 *
 * <p>A static field of such an enum is treated in the same way, since the agent does not run
 * the static initializer of an enum again: one that is not final, or a final one that holds an
 * object that can change. The constants themselves and the fields that a compiler adds are
 * left out.
 *
 * <p>The call stands before the instruction that reads or writes a field that is not final or
 * is of such a type of the JDK, and after the instruction that reads another final one, with
 * the object that was read, in the enum
 * itself and in every class that goes through the agent's transformation. It is left out in the
 * constructors and the static initializer of an enum: they run once, when the JVM makes the
 * constants. For the code that they call, the static initializer of an enum
 * tells the runtime when it begins and ends, and the runtime leaves out an access made in
 * between by the same thread. The calls change neither the operand stack nor the local
 * variables of the code around them, so the stack map frames of the class stay valid.
 *
 * <p>The methods of an enum also tell the runtime when they use a field of another class that is not final: other
 * threads can use it too, and such an access is no event. So they do for a field that is not found.
 *
 * <p>An access by {@code java.lang.reflect.Field} in transformed code is seen by the calls
 * that the agent puts around it, see {@link JmcRefusal#enumFieldRead}.
 *
 * <p>Limits: an access through a handle, an access by reflection that is itself made by
 * reflection or by code that the agent does not transform, an access by a field instruction
 * in a class that the agent does not transform, a field of an enum outside the instrumented
 * packages that a field instruction accesses, a field of an enum whose class file the loader
 * of the class that uses it does not give as a resource, and state that a constant keeps
 * elsewhere, for example in a static field of another class that is not set again, are not
 * seen.
 */
final class JmcEnumState {

    private static final String RUNTIME = "org/mpi_sws/jmc/runtime/JmcRefusal";

    /**
     * Final classes whose objects cannot change: a final field declared with one holds no
     * state. A class that a program can extend is not among them; the runtime looks at the
     * object instead.
     */
    private static final Set<String> VALUES =
            Set.of(
                    "Ljava/lang/String;",
                    "Ljava/lang/Boolean;",
                    "Ljava/lang/Byte;",
                    "Ljava/lang/Character;",
                    "Ljava/lang/Short;",
                    "Ljava/lang/Integer;",
                    "Ljava/lang/Long;",
                    "Ljava/lang/Float;",
                    "Ljava/lang/Double;",
                    "Ljava/lang/Class;",
                    "Ljava/time/Duration;",
                    "Ljava/time/Instant;",
                    "Ljava/time/LocalDate;",
                    "Ljava/time/LocalTime;",
                    "Ljava/time/LocalDateTime;",
                    "Ljava/time/Period;",
                    "Ljava/time/ZoneOffset;",
                    "Ljava/util/regex/Pattern;",
                    "Ljava/util/UUID;",
                    "Ljava/util/Locale;",
                    "Ljava/net/URI;");

    /** What the class needs of a class file. */
    private static final class Info {
        boolean isEnum;
        String superName;
        /** The instance fields, each with its descriptor if it is final, else the empty text. */
        final Map<String, String> fields = new HashMap<>();
        /** The static fields but the constants and those a compiler added, in the same form. */
        final Map<String, String> statics = new HashMap<>();
    }

    private final ClassLoader loader;
    private final Predicate<String> inScope;

    /** The class files read so far; a class that could not be read has an empty entry. */
    private final Map<String, Info> infos = new HashMap<>();

    private boolean added;

    /** Whether the class file has stack map frames, so that added code needs its own. */
    private boolean writesFrames;

    private JmcEnumState(ClassLoader loader, Predicate<String> inScope) {
        this.loader = loader;
        this.inScope = inScope;
    }

    /**
     * Adds the calls to a class.
     *
     * @param classFile the class file
     * @param loader the loader that defines the class, or {@code null} for the bootstrap loader
     * @param inScope whether the agent instruments the class with a given name (with dots)
     * @return the class file with the calls, or {@code classFile} itself if it needs none
     */
    static byte[] addCalls(byte[] classFile, ClassLoader loader, Predicate<String> inScope) {
        JmcEnumState state = new JmcEnumState(loader, inScope);
        ClassReader reader = new ClassReader(classFile);
        state.infos.put(reader.getClassName(), read(reader));
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(state.visitor(writer, reader.getClassName()), 0);
        return state.added ? writer.toByteArray() : classFile;
    }

    private ClassVisitor visitor(ClassVisitor next, String className) {
        boolean inEnum = isEnum(className);
        // The agent makes no events in it. The class of a constant can be one without the mark, which has them.
        boolean leftOut = info(className).isEnum;
        // Also an enum without such a field: its constructors can use the state of another.
        boolean bracketsInitializer = inEnum;
        return new ClassVisitor(Opcodes.ASM9, next) {
            @Override
            public void visit(
                    int version,
                    int access,
                    String name,
                    String signature,
                    String superName,
                    String[] interfaces) {
                writesFrames = (version & 0xFFFF) >= Opcodes.V1_6;
                super.visit(version, access, name, signature, superName, interfaces);
            }
            @Override
            public MethodVisitor visitMethod(
                    int access,
                    String name,
                    String descriptor,
                    String signature,
                    String[] exceptions) {
                MethodVisitor mv =
                        super.visitMethod(access, name, descriptor, signature, exceptions);
                if (mv == null) {
                    return mv;
                }
                if (inEnum && name.equals("<clinit>")) {
                    return bracketsInitializer ? bracketed(mv) : mv;
                }
                if (inEnum && name.equals("<init>")) {
                    return mv;
                }
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitFieldInsn(
                            int opcode, String owner, String field, String fieldDescriptor) {
                        boolean ofClass =
                                opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC;
                        boolean read = opcode == Opcodes.GETFIELD || opcode == Opcodes.GETSTATIC;
                        {
                            String[] found = changeable(owner, field, ofClass);
                            if (found != null && found[1] != null && !found[1].isEmpty()) {
                                // The read itself can fail: the refusal stands before it.
                                added = true;
                                super.visitLdcInsn(found[0].replace('/', '.'));
                                super.visitLdcInsn(field);
                                super.visitLdcInsn(found[1]);
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        RUNTIME,
                                        ofClass ? "enumStaticOfType" : "enumStateOfType",
                                        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
                                        false);
                                super.visitFieldInsn(opcode, owner, field, fieldDescriptor);
                                return;
                            }
                            if (found != null && found[1] == null && read) {
                                // The object decides: the call follows the read and gets it.
                                added = true;
                                super.visitFieldInsn(opcode, owner, field, fieldDescriptor);
                                super.visitInsn(Opcodes.DUP);
                                super.visitLdcInsn(found[0].replace('/', '.'));
                                super.visitLdcInsn(field);
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        RUNTIME,
                                        ofClass ? "enumStaticRead" : "enumStateRead",
                                        "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V",
                                        false);
                                return;
                            }
                            if (found != null) {
                                added = true;
                                super.visitLdcInsn(found[0].replace('/', '.'));
                                super.visitLdcInsn(field);
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        RUNTIME,
                                        ofClass ? "enumStaticUsed" : "enumStateUsed",
                                        "(Ljava/lang/String;Ljava/lang/String;)V",
                                        false);
                            } else if (leftOut && isVariableOfAnotherClass(owner, field, ofClass)) {
                                added = true;
                                super.visitLdcInsn(className.replace('/', '.'));
                                super.visitMethodInsn(
                                        Opcodes.INVOKESTATIC,
                                        "org/mpi_sws/jmc/runtime/JmcRuntime",
                                        "noteEnumUsesFields",
                                        "(Ljava/lang/String;)V",
                                        false);
                            }
                        }
                        super.visitFieldInsn(opcode, owner, field, fieldDescriptor);
                    }
                };
            }
        };
    }

    /** Tells the runtime when the static initializer of an enum begins and ends. */
    private MethodVisitor bracketed(MethodVisitor next) {
        added = true;
        return new MethodVisitor(Opcodes.ASM9, next) {
            private final Label start = new Label();

            private void call(String method) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, method, "()V", false);
            }

            @Override
            public void visitCode() {
                super.visitCode();
                call("enumInitializerBegins");
                super.visitLabel(start);
            }

            @Override
            public void visitInsn(int opcode) {
                if (opcode == Opcodes.RETURN) {
                    call("enumInitializerEnds");
                }
                super.visitInsn(opcode);
            }

            @Override
            public void visitMaxs(int maxStack, int maxLocals) {
                Label handler = new Label();
                super.visitLabel(handler);
                // After the handlers of the method, which keep their precedence.
                super.visitTryCatchBlock(start, handler, handler, null);
                if (writesFrames) {
                    super.visitFrame(
                            Opcodes.F_FULL,
                            0,
                            new Object[0],
                            1,
                            new Object[] {"java/lang/Throwable"});
                }
                call("enumInitializerEnds");
                super.visitInsn(Opcodes.ATHROW);
                super.visitMaxs(maxStack, maxLocals);
            }
        };
    }

    /**
     * Looks a field up from the class that an instruction names.
     *
     * @return the enum that declares the field and, for a field that is not final, the empty
     *     text, for a final field of a type of {@link #isOfConcurrency} the name of the type,
     *     else no text; or {@code null} if no enum inside the instrumented packages declares
     *     the field
     *     or it cannot change
     */
    private String[] changeable(String owner, String field, boolean ofClass) {
        String type = owner;
        for (int depth = 0; type != null && depth < 64 && !type.startsWith("["); depth++) {
            if (!inScope.test(type.replace('/', '.'))) {
                return null;
            }
            Info info = info(type);
            String descriptor = (ofClass ? info.statics : info.fields).get(field);
            if (descriptor != null) {
                if (!isEnum(type)) {
                    return null;
                }
                if (descriptor.isEmpty()) {
                    return new String[] {type, ""};
                }
                if (isValue(descriptor)) {
                    return null;
                }
                String always = isOfConcurrency(descriptor) ? typeName(descriptor) : null;
                return new String[] {type, always};
            }
            type = info.superName;
        }
        return null;
    }

    /** Whether a class that is no enum declares the field, and it is not final; {@code true} if it is not found. */
    private boolean isVariableOfAnotherClass(String owner, String field, boolean ofClass) {
        String type = owner;
        for (int depth = 0; type != null && depth < 64; depth++) {
            if (type.equals("java/lang/Object")) {
                // A static field: a constant of an enum, one that a compiler added, or one of an interface, all final.
                return !ofClass;
            }
            Info info = info(type);
            String kept = (ofClass ? info.statics : info.fields).get(field);
            if (kept != null) {
                return kept.isEmpty() && !isEnum(type);
            }
            type = info.superName;
        }
        return true;
    }

    private boolean isValue(String descriptor) {
        if (descriptor.length() == 1 || VALUES.contains(descriptor)) {
            return true;
        }
        if (descriptor.startsWith("[")) {
            return false;
        }
        return isEnum(descriptor.substring(1, descriptor.length() - 1));
    }

    /**
     * Whether a class is an enum or the class of an enum constant. Not every compiler marks
     * the class of a constant as an enum, so its superclasses are looked at as well.
     */
    private boolean isEnum(String type) {
        Info info = info(type);
        if (info.isEnum) {
            return true;
        }
        // The class of a constant extends its enum directly. Only a superclass inside the
        // instrumented packages is read, so that most classes cost no further class file.
        String above = info.superName;
        return above != null && inScope.test(above.replace('/', '.')) && info(above).isEnum;
    }

    /**
     * Whether a type is one of the JDK's for threads, locks, atomic values, executors and
     * concurrent collections, or a vector or stack. Their objects are state. For some of them,
     * such as the atomic values, the agent also gives instrumented code another type than the
     * enum declares, so that a read of the field fails.
     */
    private static boolean isOfConcurrency(String descriptor) {
        // An array of such a type is judged like the type.
        String element = descriptor.substring(descriptor.lastIndexOf('[') + 1);
        return element.startsWith("Ljava/util/concurrent/")
                        && !element.equals("Ljava/util/concurrent/Callable;")
                        && !element.equals("Ljava/util/concurrent/TimeUnit;")
                || element.equals("Ljava/lang/Thread;")
                || element.equals("Ljava/lang/ThreadLocal;")
                || element.length() > 2
                        && ModelledClasses.isVector(element.substring(1, element.length() - 1));
    }

    private static String typeName(String descriptor) {
        return org.objectweb.asm.Type.getType(descriptor).getClassName();
    }

    private Info info(String type) {
        return infos.computeIfAbsent(type, this::readFile);
    }

    private Info readFile(String type) {
        String file = type + ".class";
        try (InputStream in =
                loader == null
                        ? ClassLoader.getSystemResourceAsStream(file)
                        : loader.getResourceAsStream(file)) {
            return in == null ? new Info() : read(new ClassReader(in));
        } catch (Throwable e) {
            // Not readable, or a loader of the program that throws: taken as not an enum.
            return new Info();
        }
    }

    private static Info read(ClassReader reader) {
        Info info = new Info();
        info.isEnum = (reader.getAccess() & Opcodes.ACC_ENUM) != 0;
        info.superName = reader.getSuperName();
        reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public FieldVisitor visitField(
                            int access,
                            String name,
                            String descriptor,
                            String signature,
                            Object value) {
                        String kept = (access & Opcodes.ACC_FINAL) != 0 ? descriptor : "";
                        if ((access & Opcodes.ACC_STATIC) == 0) {
                            info.fields.put(name, kept);
                        } else if ((access & (Opcodes.ACC_ENUM | Opcodes.ACC_SYNTHETIC)) == 0) {
                            // Not a constant, and not a field that the compiler added.
                            info.statics.put(name, kept);
                        }
                        return null;
                    }
                },
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return info;
    }
}
