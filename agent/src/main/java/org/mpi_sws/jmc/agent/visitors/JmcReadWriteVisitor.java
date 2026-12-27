package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;


/**
 * Represents a JMC read-write visitor. Adds instrumentation to change field accesses to
 * JmcReadWrite calls.
 */
public class JmcReadWriteVisitor {

    /**
     * Class visitor for JMC read-write visitor.
     */
    public static class ReadWriteClassVisitor extends ClassVisitor {

        /** Whether the class being visited is an interface. */
        private boolean isInterface;
        /** When {@code true}, method bodies are passed through without read/write instrumentation. */
        private boolean skipInstrumentation;

        /** Set of final field names in this class (format: "owner/name") */
        private final Set<String> finalFields = new HashSet<>();

        /** The names of the fields that the compiler has added to this class. */
        private final Set<String> syntheticFields = new HashSet<>();

        /**
         * Whether only the compiler writes fields before the call of {@code super(...)}: the class file
         * names a Java source file and is older than Java 22, which allows such writes in the source.
         */
        private boolean onlySyntheticBeforeSuper;

        /** Whether the class file is older than Java 22. */
        private boolean beforeJava22;

        /**
         * Constructor.
         *
         * @param cv The underlying ClassVisitor
         */
        public ReadWriteClassVisitor(ClassVisitor cv) {
            this(cv, false);
        }

        /**
         * Constructor.
         *
         * @param cv The underlying ClassVisitor
         * @param readValues Whether a field read takes its value from the scheduling strategy
         *     when the strategy supplies one
         */
        public ReadWriteClassVisitor(ClassVisitor cv, boolean readValues) {
            this(cv, readValues, Set.of());
        }

        /**
         * Constructor.
         *
         * @param cv the underlying ClassVisitor
         * @param readValues whether a field read takes its value from the scheduling strategy
         * @param earlyFinalFields the names of the final instance fields of the class that another
         *     thread can read before they are written; see {@link EarlyFinalFields}
         */
        ReadWriteClassVisitor(
                ClassVisitor cv, boolean readValues, Set<String> earlyFinalFields) {
            super(Opcodes.ASM9, cv);
            this.readValues = readValues;
            this.earlyFinalFields = earlyFinalFields;
        }

        /** Final instance fields whose accesses are reported. */
        private final Set<String> earlyFinalFields;

        /** Whether a field read takes its value from the scheduling strategy. */
        private final boolean readValues;

        /** Internal name of the class being visited (captured in {@link #visit}). */
        private String className;

        /** Internal name of its superclass, after the replacements of the visitors before this one. */
        private String superName;

        /**
         * Captures the class name and whether it is an interface, then forwards the header.
         *
         * @param version the class file version
         * @param access the class access flags
         * @param name the internal name of the class
         * @param signature the generic signature, or {@code null}
         * @param superName the internal name of the superclass
         * @param interfaces the internal names of implemented interfaces
         */
        @Override
        public void visit(
                int version,
                int access,
                String name,
                String signature,
                String superName,
                String[] interfaces) {
            className = name;
            this.superName = superName;
            beforeJava22 = (version & 0xFFFF) < Opcodes.V22;

            if ((access & Opcodes.ACC_INTERFACE) != 0) {
                isInterface = true;
            }

            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public void visitSource(String source, String debug) {
            onlySyntheticBeforeSuper =
                    beforeJava22 && source != null && source.endsWith(".java");
            super.visitSource(source, debug);
        }

        /**
         * Records final fields (as {@code "owner/name"}) so read/write instrumentation can skip them,
         * then forwards the field declaration. A final field that no other thread can read before it is
         * written cannot race; for the others see {@link EarlyFinalFields}.
         *
         * @param access the field access flags
         * @param name the field name
         * @param descriptor the field descriptor
         * @param signature the generic signature, or {@code null}
         * @param value the constant value, or {@code null}
         * @return the delegate's {@link FieldVisitor}
         */
        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            // Track final fields
            if ((access & Opcodes.ACC_FINAL) != 0) {
                finalFields.add(className + "/" + name);
            }
            if ((access & Opcodes.ACC_SYNTHETIC) != 0) {
                syntheticFields.add(name);
            }
            return super.visitField(access, name, descriptor, signature, value);
        }



        /**
         * Wraps each method in a {@link ReadWriteMethodVisitor} to instrument its field accesses,
         * except when instrumentation is disabled ({@link #skipInstrumentation}) or the method is an
         * interface {@code <clinit>} (which is left uninstrumented).
         *
         * @param access the method access flags
         * @param name the method name
         * @param descriptor the method descriptor
         * @param signature the generic signature, or {@code null}
         * @param exceptions the declared exceptions, or {@code null}
         * @return a {@link MethodVisitor} that instruments field reads/writes, or the plain delegate
         *     visitor when instrumentation is skipped
         */
        @Override
        public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (skipInstrumentation) {
                return mv;
            }
            if (isInterface && Objects.equals(name, "<clinit>")) {
                // If this is an interface static initializer, we do not instrument it
                return mv;
            }

            ReadWriteMethodVisitor method =
                    new ReadWriteMethodVisitor(
                            mv, access, descriptor, "<init>".equals(name), className, finalFields, readValues);
            method.syntheticFields = onlySyntheticBeforeSuper ? syntheticFields : null;
            method.earlyFinalFields = earlyFinalFields;
            method.superName = superName;
            return method;
        }
    }

    /**
     * Method visitor for JMC read-write visitor.
     */
    public static class ReadWriteMethodVisitor extends LocalVarTrackingMethodVisitor {

        /** Whether the current field access was instrumented, gating the following yield and stack bump. */
        private boolean instrumented;

        /** Whether the method being visited is a constructor ({@code <init>}). */
        private final boolean constructor;
        /** For a constructor, whether {@code super(...)}/{@code this(...)} has run yet (see {@link #constructorNotInitialized}). */
        private boolean constructorInitialized = false;
        /** Internal name of the superclass. */
        private String superName;

        /**
         * The objects of this class or its superclass made in the arguments of that call whose own constructor
         * has not been called yet. The constructor of another class cannot be the one that the call names.
         */
        private int newObjects = 0;
        /** The fields that the compiler has added, or {@code null} if others can be written before {@code super(...)}. */
        private Set<String> syntheticFields;

        /** The final instance fields of the class whose accesses are reported. */
        private Set<String> earlyFinalFields = Set.of();

        /** Internal name of the class being visited. */
        private final String className;
        /** Final field keys ({@code "owner/name"}) that must not be instrumented. */
        private final Set<String> finalFields;


        /**
         * Constructor.
         *
         * @param mv         The underlying MethodVisitor
         * @param access     The method's access flags
         * @param descriptor The method descriptor (e.g., "(I)V")
         * @param constructor Whether this is a constructor
         * @param className The name of the class being visited
         * @param finalFields Set of final field keys (format: "owner/name")
         */
        public ReadWriteMethodVisitor(
                MethodVisitor mv, int access, String descriptor, boolean constructor,
                String className, Set<String> finalFields) {
            this(mv, access, descriptor, constructor, className, finalFields, false);
        }

        /** Whether a field read takes its value from the scheduling strategy. */
        private final boolean readValues;

        /**
         * Constructor.
         *
         * @param mv         The underlying MethodVisitor
         * @param access     The method's access flags
         * @param descriptor The method descriptor (e.g., "(I)V")
         * @param constructor Whether this is a constructor
         * @param className The name of the class being visited
         * @param finalFields Set of final field keys (format: "owner/name")
         * @param readValues Whether a field read takes its value from the scheduling strategy
         *     when the strategy supplies one
         */
        public ReadWriteMethodVisitor(
                MethodVisitor mv, int access, String descriptor, boolean constructor,
                String className, Set<String> finalFields, boolean readValues) {
            super(Opcodes.ASM9, mv, access, descriptor);
            this.readValues = readValues;
            this.instrumented = false;
            this.constructor = constructor;
            this.className = className;
            this.finalFields = finalFields;
        }

        /**
         * Inserts a read or write runtime-event call for an <em>instance</em> field access, unless the
         * field is exempt.
         *
         * <p>Exemptions (no instrumentation): {@code java/lang/System} fields, the compiler-generated
         * {@code $assertionsDisabled} field, a write to the object of the constructor before {@code
         * super(...)} has run (see {@link #mayWriteNewObject}), and final fields. When instrumentation is emitted,
         * {@link #instrumented} is set so the caller inserts a following yield.
         *
         * @param owner the internal name of the field's owner
         * @param isStatic whether the access is to a static field
         * @param isWrite whether this is a write ({@code true}) or a read ({@code false})
         * @param name the field name
         * @param descriptor the field descriptor
         */
        private void insertUpdateEventCall(
                String owner, boolean isStatic, boolean isWrite, String name, String descriptor) {
            if (Objects.equals(owner, "java/lang/System")) {
                // Ignore System calls
                return;
            }
            if (Objects.equals(name, "$assertionsDisabled")) {
                // Ignore assertionsDisabled field
                return;
            }
            if (isWrite && mayWriteNewObject(owner, name)) {
                return;
            }
            // Skip final fields - they don't need synchronization
            String fieldKey = owner + "/" + name;
            if (finalFields.contains(fieldKey)) {
                return;
            }
            instrumented = true;
            if (!isWrite) {
                VisitorHelper.insertRead(mv, isStatic, owner, name, descriptor);
            } else {
                VisitorHelper.insertWrite(mv, isStatic, owner, name, descriptor);
            }
        }

        /**
         * Reports whether we are inside a constructor before its {@code super(...)}/{@code this(...)}
         * call has run: the code of the arguments of that call.
         *
         * @return {@code true} only for a constructor whose initializer chain has not yet executed
         */
        private boolean constructorNotInitialized() {
            // The method we are visiting is either
            // 1. not a constructor
            // 2. or a constructor that has been initialized
            return constructor && !constructorInitialized;
        }

        /**
         * Whether a write can be one to the object of the constructor before {@code super(...)} has run.
         * The object cannot be passed to a method then, so the write is not reported. No other thread
         * can see it.
         *
         * <p>Before Java 22 the source cannot contain such a write; the compiler adds some, for the
         * outer object and captured variables. From Java 22 on, and in other languages, there can be
         * more. In a class file of Java 22 or later, or one that does not name a Java source file, a
         * write to another object of the same class is therefore not reported here.
         */
        private boolean mayWriteNewObject(String owner, String name) {
            return constructorNotInitialized()
                    && owner.equals(className)
                    && (syntheticFields == null || syntheticFields.contains(name));
        }

        /**
         * Instrument field accesses. GETFIELD and GETSTATIC are considered "Read" accesses,
         * PUTFIELD and PUTSTATIC are considered "Write" accesses.
         *
         * <p>For put instructions the top of the stack is duplicated based on the type of the
         * field.
         */
        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            boolean shouldInstrument = false;
            boolean isWrite = false;
            boolean isStatic = false;

            if (opcode == Opcodes.GETFIELD) {
                shouldInstrument = true;
            } else if (opcode == Opcodes.GETSTATIC) {
                shouldInstrument = true;
                isStatic = true;
            } else if (opcode == Opcodes.PUTFIELD) {
                shouldInstrument = true;
                isWrite = true;
            } else if (opcode == Opcodes.PUTSTATIC) {
                shouldInstrument = true;
                isWrite = true;
                isStatic = true;
            }

            if (shouldInstrument && isStatic && !isWrite) {
                // For static field READS (GETSTATIC): execute field access first, then instrument
                super.visitFieldInsn(opcode, owner, name, descriptor);
                insertStaticReadAfterCall(owner, name, descriptor);
                if (instrumented) {
                    insertYieldAfterRead(descriptor);
                    instrumented = false;
                }
            } else if (shouldInstrument && isStatic && isWrite) {
                // For static field WRITES (PUTSTATIC): duplicate value, execute write, then instrument
                if (shouldInstrumentField(owner, name)) {
                    VisitorHelper.insertStaticWriteBefore(mv, descriptor);
                    instrumented = true;
                    super.visitFieldInsn(opcode, owner, name, descriptor);
                    VisitorHelper.insertStaticWriteAfter(mv, owner, name, descriptor);
                    VisitorHelper.insertYield(mv);
                    instrumented = false;
                } else {
                    // Field should not be instrumented, just execute the instruction
                    super.visitFieldInsn(opcode, owner, name, descriptor);
                }
            } else if (shouldInstrument
                    && owner.equals(className)
                    && earlyFinalFields.contains(name)
                    && !(isWrite && mayWriteNewObject(owner, name))) {
                accessEarlyFinalField(opcode, owner, name, descriptor);
            } else if (shouldInstrument) {
                // For instance fields: instrument first, then execute
                insertUpdateEventCall(owner, false, isWrite, name, descriptor);
                super.visitFieldInsn(opcode, owner, name, descriptor);
                if (instrumented) {
                    if (isWrite) {
                        VisitorHelper.insertYield(mv);
                    } else {
                        insertYieldAfterRead(descriptor);
                    }
                    instrumented = false;
                }
            } else {
                // No instrumentation needed
                super.visitFieldInsn(opcode, owner, name, descriptor);
            }
        }

        /**
         * An access to a final field that is reported if the strategy wants it: one for message passing
         * does not, because the guard of a receive reads final fields while the runtime handles the
         * event.
         */
        private void accessEarlyFinalField(
                int opcode, String owner, String name, String descriptor) {
            Label silent = new Label();
            Label done = new Label();
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    "org/mpi_sws/jmc/runtime/JmcRuntimeUtils",
                    "reportsFinalFields",
                    "()Z",
                    false);
            mv.visitJumpInsn(Opcodes.IFEQ, silent);
            if (opcode == Opcodes.PUTFIELD) {
                VisitorHelper.insertWrite(mv, false, owner, name, descriptor);
                super.visitFieldInsn(opcode, owner, name, descriptor);
                VisitorHelper.insertYield(mv);
            } else {
                VisitorHelper.insertRead(mv, false, owner, name, descriptor);
                super.visitFieldInsn(opcode, owner, name, descriptor);
                insertYieldAfterRead(descriptor);
            }
            mv.visitJumpInsn(Opcodes.GOTO, done);
            mv.visitLabel(silent);
            super.visitFieldInsn(opcode, owner, name, descriptor);
            mv.visitLabel(done);
        }

        /**
         * Inserts the yield that follows a field read. The value read from memory is on top of
         * the stack. By default it stays there. With {@link #readValues} the yield replaces it by
         * the value the scheduling strategy supplies, if it supplies one.
         *
         * @param descriptor the field descriptor
         */
        private void insertYieldAfterRead(String descriptor) {
            if (readValues) {
                VisitorHelper.insertYieldRead(mv, descriptor);
            } else {
                VisitorHelper.insertYield(mv);
            }
        }

        /**
         * Checks whether a (static) field should be instrumented, applying the same exemptions as
         * {@link #insertUpdateEventCall}: {@code java/lang/System} fields, {@code $assertionsDisabled}
         * and final fields are excluded.
         *
         * @param owner the internal name of the field's owner
         * @param name the field name
         * @return {@code true} if the field access should be instrumented
         */
        private boolean shouldInstrumentField(String owner, String name) {
            if (Objects.equals(owner, "java/lang/System")) {
                return false;
            }
            if (Objects.equals(name, "$assertionsDisabled")) {
                return false;
            }
            String fieldKey = owner + "/" + name;
            if (finalFields.contains(fieldKey)) {
                return false;
            }
            return true;
        }

        /**
         * Inserts the read-event instrumentation for a static field read, emitted <em>after</em> the
         * {@code GETSTATIC} instruction (delegating to {@link VisitorHelper#insertStaticReadAfter}).
         * Does nothing for an exempt field (see {@link #shouldInstrumentField}); otherwise sets {@link
         * #instrumented} so the caller inserts a following yield.
         *
         * @param owner the internal name of the field's owner
         * @param name the field name
         * @param descriptor the field descriptor
         */
        private void insertStaticReadAfterCall(String owner, String name, String descriptor) {
            if (!shouldInstrumentField(owner, name)) {
                return;
            }
            instrumented = true;
            VisitorHelper.insertStaticReadAfter(mv, owner, name, descriptor);
        }


        /**
         * Tracks constructor initialization; it does not itself instrument calls. An {@code
         * INVOKESPECIAL <init>} that is not the one of an object made in the arguments marks the
         * constructor's {@code super(...)}/{@code this(...)} as having run (setting {@link #constructorInitialized}), which re-enables field-write instrumentation
         * for the remainder of the constructor. The call is forwarded unchanged.
         *
         * @param opcode the invocation opcode
         * @param owner the internal name of the method's owner
         * @param name the method name
         * @param descriptor the method descriptor
         * @param isInterface whether the owner is an interface
         */
        @Override
        public void visitMethodInsn(
                int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (opcode == Opcodes.INVOKESPECIAL) {
                // We do not instrument method calls in this visit method
                if (Objects.equals(name, "<init>") && canBeOfThisObject(owner)) {
                    // If this is a constructor, we need to track if it has been initialized
                    if (newObjects > 0) {
                        newObjects--;
                    } else {
                        constructorInitialized = true;
                    }
                }
            }
            if (writesFieldsUnseen(owner, name)) {
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        "org/mpi_sws/jmc/runtime/JmcRuntimeUtils",
                        "noteUnseenWrites",
                        "()V",
                        false);
            }
            // We do not instrument method calls in this visit method
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
        }

        /**
         * Whether the method of the JDK writes fields of objects of the program, which JMC does not see. Not
         * found: a call by a method reference or method handle, and one in a class that is not instrumented.
         */
        private static boolean writesFieldsUnseen(String owner, String name) {
            return owner.equals("java/lang/reflect/Field")
                            && name.startsWith("set")
                            && !name.equals("setAccessible")
                    || (owner.equals("java/io/ObjectInputStream") || owner.equals("java/io/ObjectInput"))
                            && (name.equals("readObject") || name.equals("readUnshared"));
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            if (opcode == Opcodes.NEW && constructorNotInitialized() && canBeOfThisObject(type)) {
                newObjects++;
            }
            super.visitTypeInsn(opcode, type);
        }

        /** Whether {@code super(...)} or {@code this(...)} calls a constructor of this class. */
        private boolean canBeOfThisObject(String type) {
            return type.equals(className) || type.equals(superName);
        }

        /** The handlers of the blocks that start at a label. */
        private final Map<Label, List<Label>> handlersFrom = new HashMap<>();

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
            if (constructor) {
                handlersFrom.computeIfAbsent(start, k -> new ArrayList<>()).add(handler);
            }
            super.visitTryCatchBlock(start, end, handler, type);
        }

        /** The values of {@link #newObjects} and {@link #constructorInitialized} at a jump. */
        private record AtJump(int newObjects, boolean initialized) {}

        /**
         * What holds at a label, by the first jump to it, or at the start of the block that it handles. An object made in the arguments may never get its
         * constructor called, because an argument of that throws. The code after the throw is reached by a jump
         * from elsewhere, and what holds there does not follow from the code before it in the class file.
         */
        private final Map<Label, AtJump> atLabels = new HashMap<>();

        /** Whether the code before the current place does not go on to it. */
        private boolean onlyByJump;

        private void jumpsTo(Label label) {
            if (constructor) {
                atLabels.putIfAbsent(label, new AtJump(newObjects, constructorInitialized));
            }
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            jumpsTo(label);
            onlyByJump = opcode == Opcodes.GOTO;
            super.visitJumpInsn(opcode, label);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            jumpsTo(dflt);
            for (Label label : labels) {
                jumpsTo(label);
            }
            onlyByJump = true;
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            jumpsTo(dflt);
            for (Label label : labels) {
                jumpsTo(label);
            }
            onlyByJump = true;
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitLabel(Label label) {
            AtJump state = atLabels.get(label);
            if (onlyByJump && state != null) {
                newObjects = state.newObjects();
                constructorInitialized = state.initialized();
            }
            onlyByJump = false;
            handlersFrom.getOrDefault(label, List.of()).forEach(this::jumpsTo);
            super.visitLabel(label);
        }

        /**
         * The generated methods of a record read its components without an instruction for it. If one of them can
         * be read before it is written, such a method ends the check as not supported.
         */
        @Override
        public void visitInvokeDynamicInsn(
                String name, String descriptor, Handle bootstrap, Object... arguments) {
            if (!earlyFinalFields.isEmpty()
                    && bootstrap.getOwner().equals("java/lang/runtime/ObjectMethods")) {
                super.visitLdcInsn(className.replace('/', '.') + "." + name + "()");
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        "org/mpi_sws/jmc/runtime/JmcRuntimeUtils",
                        "refuseEarlyRecord",
                        "(Ljava/lang/String;)V",
                        false);
            }
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
        }

        /** The class whose static methods stand for the array load and store instructions. */
        private static final String ARRAYS = "org/mpi_sws/jmc/runtime/JmcArrays";

        /**
         * With the option {@code readValues}, replaces an array load or store instruction by a
         * call that reports the access as an event and, for a load, returns the value the
         * strategy supplies. The call takes the operands of the instruction and leaves its
         * result. For {@code aaload} the instruction is kept, because only it gives the value
         * the static type of the element; a call before it reports the read, and one after it
         * restores the element. Without the option the instructions are not changed.
         *
         * @param opcode the opcode of the instruction
         */
        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.ATHROW || opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                onlyByJump = true;
            }
            if (!readValues) {
                super.visitInsn(opcode);
                return;
            }
            String name;
            String descriptor;
            switch (opcode) {
                case Opcodes.IALOAD:
                    name = "loadInt";
                    descriptor = "([II)I";
                    break;
                case Opcodes.LALOAD:
                    name = "loadLong";
                    descriptor = "([JI)J";
                    break;
                case Opcodes.FALOAD:
                    name = "loadFloat";
                    descriptor = "([FI)F";
                    break;
                case Opcodes.DALOAD:
                    name = "loadDouble";
                    descriptor = "([DI)D";
                    break;
                case Opcodes.CALOAD:
                    name = "loadChar";
                    descriptor = "([CI)C";
                    break;
                case Opcodes.SALOAD:
                    name = "loadShort";
                    descriptor = "([SI)S";
                    break;
                case Opcodes.BALOAD:
                    name = "loadByte";
                    descriptor = "(Ljava/lang/Object;I)I";
                    break;
                case Opcodes.IASTORE:
                    name = "storeInt";
                    descriptor = "([III)V";
                    break;
                case Opcodes.LASTORE:
                    name = "storeLong";
                    descriptor = "([JIJ)V";
                    break;
                case Opcodes.FASTORE:
                    name = "storeFloat";
                    descriptor = "([FIF)V";
                    break;
                case Opcodes.DASTORE:
                    name = "storeDouble";
                    descriptor = "([DID)V";
                    break;
                case Opcodes.CASTORE:
                    name = "storeChar";
                    descriptor = "([CIC)V";
                    break;
                case Opcodes.SASTORE:
                    name = "storeShort";
                    descriptor = "([SIS)V";
                    break;
                case Opcodes.BASTORE:
                    name = "storeByte";
                    descriptor = "(Ljava/lang/Object;II)V";
                    break;
                case Opcodes.AASTORE:
                    name = "storeRef";
                    descriptor = "([Ljava/lang/Object;ILjava/lang/Object;)V";
                    break;
                case Opcodes.AALOAD:
                    mv.visitInsn(Opcodes.DUP2);
                    mv.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            ARRAYS,
                            "readRef",
                            "([Ljava/lang/Object;I)V",
                            false);
                    super.visitInsn(opcode);
                    mv.visitMethodInsn(
                            Opcodes.INVOKESTATIC, ARRAYS, "restoreRef", "()V", false);
                    return;
                default:
                    super.visitInsn(opcode);
                    return;
            }
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, ARRAYS, name, descriptor, false);
        }

        /**
         * Forwards the max-stack/max-locals, reserving extra operand-stack slots when field-access
         * instrumentation was emitted (the inserted event calls duplicate values on the stack).
         *
         * @param maxStack the operand-stack size computed for the method
         * @param maxLocals the local-variable count computed for the method
         */
        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            if (instrumented) {
                super.visitMaxs(maxStack + 3, maxLocals);
            } else {
                super.visitMaxs(maxStack, maxLocals);
            }
        }
    }
}
