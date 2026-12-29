package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.HashSet;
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
            super(Opcodes.ASM9, cv);
            this.readValues = readValues;
            this.emittedFinalStatics = null;
        }

        /** Whether a field read takes its value from the scheduling strategy. */
        private final boolean readValues;

        /**
         * Constructor for the chain that manages static initialization.
         *
         * <p>In that chain the visitor that removes {@code final} from static fields runs after
         * this one, so the access flags seen in {@link #visitField} do not tell which static
         * fields are still final in the emitted class. That set is passed in instead; a static
         * final outside it is assigned at the first use of the class in an execution, and its
         * accesses are instrumented. Fields are then identified by name and descriptor, so two
         * fields of one name are kept apart.
         *
         * @param cv The underlying ClassVisitor
         * @param readValues Whether a field read takes its value from the scheduling strategy
         *     when the strategy supplies one
         * @param emittedFinalStatics keys ({@link JmcClassMetadata#key}) of the static fields that
         *     stay final in the emitted class
         */
        public ReadWriteClassVisitor(
                ClassVisitor cv, boolean readValues, Set<String> emittedFinalStatics) {
            super(Opcodes.ASM9, cv);
            this.readValues = readValues;
            this.emittedFinalStatics = emittedFinalStatics;
        }

        /**
         * Keys of the static fields that stay final in the emitted class when static
         * initialization is managed; {@code null} in the legacy chain.
         */
        private final Set<String> emittedFinalStatics;

        /** Internal name of the class being visited (captured in {@link #visit}). */
        private String className;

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

            if ((access & Opcodes.ACC_INTERFACE) != 0) {
                isInterface = true;
            }

            super.visit(version, access, name, signature, superName, interfaces);
        }

        /**
         * Records final fields so read/write instrumentation can skip them — final fields cannot
         * race — then forwards the field declaration. In the legacy chain a field is recorded as
         * {@code "owner/name"}. When static initialization is managed it is recorded under its
         * {@link JmcClassMetadata#key name-and-descriptor key}, and a static field only if it is
         * still final in the emitted class: in a class, if the passed set names it; in an
         * interface, whose fields are emitted unchanged, if it is declared final.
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
            if (emittedFinalStatics != null) {
                // An interface is emitted with its fields as they are, so the access flags
                // decide there. They must: a visitor upstream may have changed the descriptor of
                // a field, and the passed set, built from the received class file, then does
                // not contain the field's key.
                boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
                if (isStatic && !isInterface
                        ? emittedFinalStatics.contains(JmcClassMetadata.key(name, descriptor))
                        : (access & Opcodes.ACC_FINAL) != 0) {
                    finalFields.add(JmcClassMetadata.key(name, descriptor));
                }
            } else if ((access & Opcodes.ACC_FINAL) != 0) {
                finalFields.add(className + "/" + name);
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

            return new ReadWriteMethodVisitor(
                    mv, access, descriptor, "<init>".equals(name), className, finalFields,
                    readValues, emittedFinalStatics != null);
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

        /** Internal name of the class being visited. */
        private final String className;
        /**
         * Final field keys that must not be instrumented: {@code "owner/name"}, or, when {@link
         * #managedStatics} is set, the {@link JmcClassMetadata#key} of each final field of the
         * class being visited.
         */
        private final Set<String> finalFields;
        /** Whether the class is instrumented by the chain that manages static initialization. */
        private final boolean managedStatics;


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
            this(mv, access, descriptor, constructor, className, finalFields, false, false);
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
         * @param finalFields Set of final field keys: "owner/name", or the name-and-descriptor
         *     keys of the visited class's final fields when {@code managedStatics} is set
         * @param readValues Whether a field read takes its value from the scheduling strategy
         *     when the strategy supplies one
         * @param managedStatics whether the class is instrumented by the chain that manages
         *     static initialization
         */
        public ReadWriteMethodVisitor(
                MethodVisitor mv, int access, String descriptor, boolean constructor,
                String className, Set<String> finalFields, boolean readValues,
                boolean managedStatics) {
            super(Opcodes.ASM9, mv, access, descriptor);
            this.readValues = readValues;
            this.instrumented = false;
            this.constructor = constructor;
            this.className = className;
            this.finalFields = finalFields;
            this.managedStatics = managedStatics;
        }

        /**
         * Tells whether a field access is exempt because of the field itself: the
         * compiler-generated {@code $assertionsDisabled} field, or a final field of the class
         * being visited.
         *
         * <p>When static initialization is managed, an access is exempt exactly if it names the
         * class being visited as owner and the field is in {@link #finalFields}. No field is
         * exempt by its name: a field called {@code $assertionsDisabled} that is not the
         * compiler's assertion-status field of this class, in this or in any other class, is an
         * ordinary field that a program can write.
         *
         * @param owner the internal name of the field's owner
         * @param name the field name
         * @param descriptor the field descriptor
         * @return {@code true} if the access must not be instrumented
         */
        private boolean isExemptField(String owner, String name, String descriptor) {
            if (managedStatics) {
                return Objects.equals(owner, className)
                        && finalFields.contains(JmcClassMetadata.key(name, descriptor));
            }
            if (Objects.equals(name, "$assertionsDisabled")) {
                // Ignore assertionsDisabled field
                return true;
            }
            // Skip final fields - they don't need synchronization
            return finalFields.contains(owner + "/" + name);
        }

        /**
         * Inserts a read or write runtime-event call for an <em>instance</em> field access, unless the
         * field is exempt.
         *
         * <p>Exemptions (no instrumentation): {@code java/lang/System} fields, a constructor's
         * fields before {@code super(...)} has run (see {@link #constructorNotInitialized}), and
         * the fields {@link #isExemptField} names: final fields and, in the legacy chain only,
         * every field called {@code $assertionsDisabled}. When instrumentation is emitted,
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
            if (constructorNotInitialized()) {
                return;
            }
            if (isExemptField(owner, name, descriptor)) {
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
         * call has run — the window in which field writes must not be instrumented (the object is not
         * yet fully constructed).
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
                if (shouldInstrumentField(owner, name, descriptor)) {
                    VisitorHelper.insertStaticWriteBefore(mv, descriptor);
                    instrumented = true;
                    super.visitFieldInsn(opcode, owner, name, descriptor);
                    VisitorHelper.insertStaticWriteAfter(mv, owner, name, descriptor);
                    VisitorHelper.insertYield(mv);
                    instrumented = false;
                } else {
                    // Field should not be instrumented, just execute the instruction
                    super.visitFieldInsn(opcode, owner, name, descriptor);
                    insertUsedCall(owner, name, descriptor, true);
                }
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
         * {@link #insertUpdateEventCall}: {@code java/lang/System} fields, pre-{@code super()}
         * constructor fields, and the fields {@link #isExemptField} names are all excluded.
         *
         * @param owner the internal name of the field's owner
         * @param name the field name
         * @param descriptor the field descriptor
         * @return {@code true} if the field access should be instrumented
         */
        private boolean shouldInstrumentField(String owner, String name, String descriptor) {
            if (Objects.equals(owner, "java/lang/System")) {
                return false;
            }
            if (constructorNotInitialized()) {
                return false;
            }
            return !isExemptField(owner, name, descriptor);
        }

        /**
         * After an access to a static field that gets no event: tells the runtime that the field
         * is used. The runtime looks for static initializers that need each other. Nothing is
         * emitted when static initialization is managed: no initializer is run again then.
         */
        private void insertUsedCall(String owner, String name, String descriptor, boolean write) {
            if (managedStatics
                    || Objects.equals(owner, "java/lang/System")
                    || Objects.equals(name, "$assertionsDisabled")) {
                return;
            }
            mv.visitLdcInsn(owner);
            mv.visitLdcInsn(name);
            mv.visitLdcInsn(descriptor);
            mv.visitInsn(write ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    "org/mpi_sws/jmc/runtime/StaticInitOrder",
                    "used",
                    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)V",
                    false);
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
            if (!shouldInstrumentField(owner, name, descriptor)) {
                insertUsedCall(owner, name, descriptor, false);
                return;
            }
            instrumented = true;
            VisitorHelper.insertStaticReadAfter(mv, owner, name, descriptor);
        }


        /**
         * Tracks constructor initialization; it does not itself instrument calls. An {@code
         * INVOKESPECIAL <init>} marks the constructor's {@code super(...)}/{@code this(...)} as having
         * run (setting {@link #constructorInitialized}), which re-enables field-write instrumentation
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
                if (Objects.equals(name, "<init>")) {
                    // If this is a constructor, we need to track if it has been initialized
                    constructorInitialized = true;
                }
            }
            if (!managedStatics && reachesUnseenField(owner, name)) {
                // The runtime does not see which field the call reaches. It looks for static
                // initializers that need each other, and has to know that one may do so here.
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        "org/mpi_sws/jmc/runtime/StaticInitOrder",
                        "unseen",
                        "()V",
                        false);
            }
            // We do not instrument method calls in this visit method
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
        }

        /** Returns whether the call reads or writes a field by reflection or through a handle. */
        private static boolean reachesUnseenField(String owner, String name) {
            switch (owner) {
                case "java/lang/reflect/Field":
                    return name.startsWith("get") && FIELD_VALUES.contains(name.substring(3))
                            || name.startsWith("set") && FIELD_VALUES.contains(name.substring(3));
                case "java/lang/invoke/VarHandle":
                    return name.startsWith("get")
                            || name.startsWith("set")
                            || name.startsWith("compareAnd")
                            || name.startsWith("weakCompareAnd");
                case "java/lang/invoke/MethodHandle":
                    return name.startsWith("invoke");
                default:
                    return false;
            }
        }

        /** What follows {@code get} or {@code set} in the names of the methods of a field. */
        private static final Set<String> FIELD_VALUES =
                Set.of(
                        "", "Boolean", "Byte", "Char", "Short", "Int", "Long", "Float", "Double");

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
