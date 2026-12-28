package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pre-pass over a class file, as the agent received it, that decides how each static field is
 * treated when JMC manages static initialization.
 *
 * <p>With managed static initialization the class's {@code <clinit>} is emptied, its body moves
 * to a generated method, and a second generated method stores the preparation values into the
 * static fields. At the first use of the class in an execution, JMC runs the second method and
 * then the first; in an execution that does not use the class it runs neither. A static field
 * assigned outside {@code <clinit>} must not be {@code final}, so a static final that the class
 * writes loses the modifier. Two kinds keep it, and are neither reset nor re-assigned:
 *
 * <ul>
 *   <li>a static final field that the class <b>never legally writes</b>. It holds for ever the
 *       value the JVM gives it when the class is prepared: its {@code ConstantValue}, or the
 *       default of its type. Which writes are legal depends on the class-file version. From
 *       version 53 on, only {@code <clinit>} may assign a static final ({@code putstatic}
 *       elsewhere throws {@code IllegalAccessError}), so only the writes of {@code <clinit>}
 *       count, and a write elsewhere keeps throwing because the field keeps the modifier. In
 *       older class files every method of the class may assign it, so a write anywhere in the
 *       class counts. A write is recognized by the field's name and descriptor, whatever class
 *       the instruction names as owner: an instruction that names a subclass resolves to the
 *       field of this class if the subclass does not declare one, and which case holds cannot be
 *       known without loading classes. A field can therefore be taken for written when it is
 *       not; it then merely loses {@code final} and is reset to the value it has anyway.
 *   <li>the compiler's <b>assertion-status field</b>: {@code static final synthetic boolean
 *       $assertionsDisabled} without {@code ConstantValue}, assigned exactly once in the class,
 *       by the instruction sequence javac puts at the start of {@code <clinit>} ({@code ldc
 *       <class>; invokevirtual Class.desiredAssertionStatus; ifne; iconst_1; goto; iconst_0;
 *       putstatic}). That sequence stays in {@code <clinit>}. A field of that name which does
 *       not match is an ordinary static field.
 * </ul>
 *
 * <p>Whether a static final keeps the modifier depends on whether {@code <clinit>} writes it,
 * which is not visible when the field declaration is visited. The decision is therefore taken
 * here, before the instrumentation chain is built, and handed to the visitors that need it.
 *
 * <p>The scan also refuses a class that declares a method under a name JMC generates.
 */
public final class JmcStaticInitScan {

    /** Name of the field javac generates to cache the assertion status of a class. */
    static final String ASSERTIONS_DISABLED = "$assertionsDisabled";

    /** First class-file major version in which only {@code <clinit>} may assign a static final. */
    private static final int FINAL_WRITE_RESTRICTED_SINCE = Opcodes.V9;

    /** Suffix {@link JmcSyncMethodVisitor} appends to the renamed body of a synchronized method. */
    private static final String UNSYNCHRONIZED_SUFFIX = "$unsynchronized";

    /**
     * Prefix of the method names that managed static initialization generates in a class; a
     * program may not declare a method with it, nor one with the suffix of a renamed body.
     */
    private static final String GENERATED_PREFIX = "$jmc$";

    /**
     * Methods, with their descriptors, that the instrumentation adds to a class that is no
     * interface. A class that declares one of them would get it twice.
     */
    private static final Set<String> ADDED_METHODS =
            Set.of(
                    JmcClassMetadata.key("jmcHashCode", "()I"),
                    JmcClassMetadata.key("jmcEquals", "(Ljava/lang/Object;)Z"),
                    JmcClassMetadata.key("jmcToString", "()Ljava/lang/String;"));

    /** Internal name of the scanned class. */
    private final String className;

    /** Whether the scanned class is an interface. */
    private final boolean isInterface;

    /** Keys of the static fields that stay {@code final} in the instrumented class. */
    private final Set<String> emittedFinalStatics;

    /** Keys of all fields, static or not, that are {@code final} in the received class file. */
    private final Set<String> originalFinalFields;

    /**
     * The class constant javac's assertion-status sequence loads, or {@code null} if the class
     * has no assertion-status field in the recognized form.
     */
    private final Type assertionStatusClass;

    /**
     * @param className the internal name of the scanned class
     * @param isInterface whether it is an interface
     * @param emittedFinalStatics keys of the static fields that stay {@code final}
     * @param originalFinalFields keys of the fields that are {@code final} in the received file
     * @param assertionStatusClass the class constant of javac's assertion-status sequence, or
     *     {@code null}
     */
    private JmcStaticInitScan(
            String className,
            boolean isInterface,
            Set<String> emittedFinalStatics,
            Set<String> originalFinalFields,
            Type assertionStatusClass) {
        this.className = className;
        this.isInterface = isInterface;
        this.emittedFinalStatics = Set.copyOf(emittedFinalStatics);
        this.originalFinalFields = Set.copyOf(originalFinalFields);
        this.assertionStatusClass = assertionStatusClass;
    }

    /**
     * Scans a class file.
     *
     * @param classFileBuffer the class file as the agent received it
     * @return the result of the scan
     */
    public static JmcStaticInitScan scan(byte[] classFileBuffer) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(classFileBuffer)
                .accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        boolean isInterface = (node.access & Opcodes.ACC_INTERFACE) != 0;

        MethodNode clinit = null;
        // How often a static field of each name and descriptor is written, anywhere in the
        // class, and which of them <clinit> writes.
        Map<String, Integer> writesAnywhere = new HashMap<>();
        Set<String> writtenByClinit = new HashSet<>();
        boolean onlyClinitMayWrite = (node.version & 0xFFFF) >= FINAL_WRITE_RESTRICTED_SINCE;
        for (MethodNode method : node.methods) {
            boolean isClinit = "<clinit>".equals(method.name) && "()V".equals(method.desc);
            if (isClinit) {
                clinit = method;
            }
            for (AbstractInsnNode insn : method.instructions) {
                if (insn.getOpcode() == Opcodes.PUTSTATIC) {
                    FieldInsnNode put = (FieldInsnNode) insn;
                    // Any owner: see the class comment on subclass-qualified references. A key
                    // that is not a field of this class is never looked up.
                    String key = JmcClassMetadata.key(put.name, put.desc);
                    writesAnywhere.merge(key, 1, Integer::sum);
                    if (isClinit) {
                        writtenByClinit.add(key);
                    }
                }
            }
        }

        Set<String> originalFinal = new HashSet<>();
        Set<String> emittedFinal = new HashSet<>();
        Type assertionStatusClass = null;
        for (FieldNode field : node.fields) {
            String key = JmcClassMetadata.key(field.name, field.desc);
            if ((field.access & Opcodes.ACC_FINAL) == 0) {
                continue;
            }
            originalFinal.add(key);
            if ((field.access & Opcodes.ACC_STATIC) == 0) {
                continue;
            }
            if (isInterface) {
                // Nothing is generated for an interface; its fields stay as they are.
                emittedFinal.add(key);
            } else if (onlyClinitMayWrite
                    ? !writtenByClinit.contains(key)
                    : !writesAnywhere.containsKey(key)) {
                emittedFinal.add(key);
            } else if (field.value == null
                    && ASSERTIONS_DISABLED.equals(field.name)
                    && "Z".equals(field.desc)
                    && (field.access & Opcodes.ACC_SYNTHETIC) != 0
                    && writesAnywhere.getOrDefault(key, 0) == 1
                    && clinit != null) {
                Type loaded = assertionStatusPrologue(clinit, node.name);
                if (loaded != null) {
                    assertionStatusClass = loaded;
                    emittedFinal.add(key);
                }
            }
        }
        return new JmcStaticInitScan(
                node.name, isInterface, emittedFinal, originalFinal, assertionStatusClass);
    }

    /** The class that takes the place of {@code Thread} as a superclass. */
    private static final String JMC_THREAD = "org/mpi_sws/jmc/api/util/concurrent/JmcThread";

    /**
     * Refuses a class that declares a method the instrumentation would generate or take for a
     * generated one: a name with the prefix of the generated methods or with the suffix of the
     * renamed body of a synchronized method, and a method that the instrumentation adds under
     * the same name and descriptor.
     *
     * @param classFileBuffer the class file as the agent received it
     * @param hierarchy the superclasses of the classes of the program
     * @throws JmcUnsupportedFeatureException if the class declares such a method; the message
     *     gives the reserved name and the descriptor
     */
    public static void rejectReservedNames(byte[] classFileBuffer, ClassHierarchy hierarchy) {
        ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(classFileBuffer)
                .accept(
                        node,
                        ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        Set<String> declared = new HashSet<>();
        for (MethodNode method : node.methods) {
            declared.add(JmcClassMetadata.key(method.name, method.desc));
        }
        boolean isInterface = (node.access & Opcodes.ACC_INTERFACE) != 0;
        // The body of run() of a subclass of Thread moves to run1(), also where the class
        // extends Thread through other classes of the program.
        boolean movesRun =
                declared.contains(JmcClassMetadata.key("run", "()V"))
                        && node.superName != null
                        && ("java/lang/Thread".equals(node.superName)
                                || (!"java/lang/Object".equals(node.superName)
                                        && !JMC_THREAD.equals(node.superName)
                                        && hierarchy.extendsReplaced(node.name, JMC_THREAD)));
        for (MethodNode method : node.methods) {
            String key = JmcClassMetadata.key(method.name, method.desc);
            if ((!isInterface && ADDED_METHODS.contains(key))
                    || (movesRun && key.equals(JmcClassMetadata.key("run1", "()V")))) {
                throw reserved(method.name, method.desc);
            }
            // A method with such a name is taken for a generated one and gets no call that
            // initializes the class.
            if (method.name.startsWith(GENERATED_PREFIX)
                    || method.name.endsWith(UNSYNCHRONIZED_SUFFIX)) {
                throw reserved(method.name, method.desc);
            }
        }
    }

    /**
     * Builds the rejection of a class that declares a reserved method name.
     *
     * @param name the reserved name the class declares
     * @param descriptor the descriptor of that method
     * @return the exception to throw
     */
    private static JmcUnsupportedFeatureException reserved(String name, String descriptor) {
        return new JmcUnsupportedFeatureException(
                "Unsupported member: the method name "
                        + name
                        + descriptor
                        + " is reserved for JMC's generated methods");
    }

    /**
     * Recognizes javac's assertion-status sequence at the start of a static initializer.
     *
     * <p>The first seven instructions must be {@code ldc <class>; invokevirtual
     * java/lang/Class.desiredAssertionStatus()Z; ifne A; iconst_1; goto B; A: iconst_0; B:
     * putstatic <owner>.$assertionsDisabled:Z}, and no branch, switch or exception table entry of
     * the method may refer to a label placed before the end of that sequence, other than the two
     * branches of the sequence itself.
     *
     * @param clinit the static initializer
     * @param owner the internal name of the class
     * @return the class constant the sequence loads, or {@code null} if the initializer does not
     *     start with the sequence
     */
    static Type assertionStatusPrologue(MethodNode clinit, String owner) {
        List<AbstractInsnNode> real = new ArrayList<>(7);
        for (AbstractInsnNode insn : clinit.instructions) {
            if (insn.getOpcode() >= 0) {
                real.add(insn);
                if (real.size() == 7) {
                    break;
                }
            }
        }
        if (!isAssertionStatusSequence(real, owner)) {
            return null;
        }
        AbstractInsnNode last = real.get(6);
        Set<LabelNode> inside = new HashSet<>();
        for (AbstractInsnNode insn = clinit.instructions.getFirst();
                insn != last;
                insn = insn.getNext()) {
            if (insn instanceof LabelNode) {
                inside.add((LabelNode) insn);
            }
        }
        for (AbstractInsnNode insn : clinit.instructions) {
            if (insn == real.get(2) || insn == real.get(4)) {
                continue;
            }
            if (insn instanceof JumpInsnNode && inside.contains(((JumpInsnNode) insn).label)) {
                return null;
            }
            if (insn instanceof TableSwitchInsnNode) {
                TableSwitchInsnNode sw = (TableSwitchInsnNode) insn;
                if (inside.contains(sw.dflt) || sw.labels.stream().anyMatch(inside::contains)) {
                    return null;
                }
            }
            if (insn instanceof LookupSwitchInsnNode) {
                LookupSwitchInsnNode sw = (LookupSwitchInsnNode) insn;
                if (inside.contains(sw.dflt) || sw.labels.stream().anyMatch(inside::contains)) {
                    return null;
                }
            }
        }
        for (TryCatchBlockNode block : clinit.tryCatchBlocks) {
            if (inside.contains(block.start)
                    || inside.contains(block.end)
                    || inside.contains(block.handler)) {
                return null;
            }
        }
        return (Type) ((LdcInsnNode) real.get(0)).cst;
    }

    /**
     * Checks the shape of seven consecutive instructions against javac's assertion-status
     * sequence, including that each of its two branches targets the instruction javac targets.
     *
     * @param real seven instructions (no labels, frames or line numbers), or fewer
     * @param owner the internal name of the class whose field the sequence must assign
     * @return {@code true} if they form the sequence
     */
    static boolean isAssertionStatusSequence(List<AbstractInsnNode> real, String owner) {
        if (real.size() != 7) {
            return false;
        }
        AbstractInsnNode ldc = real.get(0);
        if (!(ldc instanceof LdcInsnNode)
                || !(((LdcInsnNode) ldc).cst instanceof Type)
                || ((Type) ((LdcInsnNode) ldc).cst).getSort() != Type.OBJECT) {
            return false;
        }
        AbstractInsnNode call = real.get(1);
        if (call.getOpcode() != Opcodes.INVOKEVIRTUAL) {
            return false;
        }
        MethodInsnNode invoke = (MethodInsnNode) call;
        if (!"java/lang/Class".equals(invoke.owner)
                || !"desiredAssertionStatus".equals(invoke.name)
                || !"()Z".equals(invoke.desc)) {
            return false;
        }
        if (real.get(2).getOpcode() != Opcodes.IFNE
                || real.get(3).getOpcode() != Opcodes.ICONST_1
                || real.get(4).getOpcode() != Opcodes.GOTO
                || real.get(5).getOpcode() != Opcodes.ICONST_0
                || real.get(6).getOpcode() != Opcodes.PUTSTATIC) {
            return false;
        }
        FieldInsnNode put = (FieldInsnNode) real.get(6);
        if (!owner.equals(put.owner)
                || !ASSERTIONS_DISABLED.equals(put.name)
                || !"Z".equals(put.desc)) {
            return false;
        }
        return nextReal(((JumpInsnNode) real.get(2)).label) == real.get(5)
                && nextReal(((JumpInsnNode) real.get(4)).label) == real.get(6);
    }

    /**
     * Returns the first instruction after a position that is not a label, frame or line number.
     *
     * @param from the position
     * @return the next real instruction, or {@code null} at the end of the method
     */
    private static AbstractInsnNode nextReal(AbstractInsnNode from) {
        AbstractInsnNode insn = from;
        while (insn != null && insn.getOpcode() < 0) {
            insn = insn.getNext();
        }
        return insn;
    }

    /**
     * Returns the internal name of the scanned class.
     *
     * @return the internal name
     */
    public String getClassName() {
        return className;
    }

    /**
     * Tells whether the scanned class is an interface.
     *
     * @return {@code true} for an interface
     */
    public boolean isInterface() {
        return isInterface;
    }

    /**
     * Tells whether a static field stays {@code final} in the instrumented class.
     *
     * @param name the field's name
     * @param descriptor the field's descriptor
     * @return {@code true} for a static final the class never legally writes, for the recognized
     *     assertion-status field, and for every static final of an interface
     */
    public boolean isEmittedFinalStatic(String name, String descriptor) {
        return emittedFinalStatics.contains(JmcClassMetadata.key(name, descriptor));
    }

    /**
     * Returns the keys ({@link JmcClassMetadata#key}) of the static fields that stay {@code
     * final} in the instrumented class.
     *
     * @return the keys (unmodifiable)
     */
    public Set<String> getEmittedFinalStatics() {
        return emittedFinalStatics;
    }

    /**
     * Returns the keys of all fields that are {@code final} in the received class file.
     *
     * @return the keys (unmodifiable)
     */
    public Set<String> getOriginalFinalFields() {
        return originalFinalFields;
    }

    /**
     * Returns the class constant loaded by javac's assertion-status sequence.
     *
     * @return the constant, or {@code null} if the class has no assertion-status field in the
     *     recognized form
     */
    public Type getAssertionStatusClass() {
        return assertionStatusClass;
    }
}
