package org.mpi_sws.jmc.agent;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceClassVisitor;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bytecode inspection for the tests of the static-initialization split: parsing, member lookup,
 * references to JMC, instrumentation next to a field access, the stores of a reset method, and a
 * loader that defines transformed class files.
 */
final class StaticsAsm {

    /** Prefix of every JMC internal name (runtime, API, agent). */
    static final String JMC_PREFIX = "org/mpi_sws/jmc/";

    /** Internal name of the runtime helper whose methods report field events. */
    static final String RUNTIME_UTILS = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils";

    /** Internal name of the runtime class that initializes a class at its first use. */
    static final String STATIC_INIT = "org/mpi_sws/jmc/runtime/StaticInit";

    /** Name of the generated reset method. */
    static final String RESET = "$jmc$staticReset";

    /** Name of the generated initializer-body method. */
    static final String BODY = "$jmc$staticInitBody";

    /** Marker for a {@code null} stored by a reset method. */
    static final Object NULL = new Object() {
        @Override
        public String toString() {
            return "null";
        }
    };

    /** Not instantiable. */
    private StaticsAsm() {}

    /**
     * Parses a class file, frames expanded.
     *
     * @param bytes the class file
     * @return the tree
     */
    static ClassNode node(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, ClassReader.EXPAND_FRAMES);
        return cn;
    }

    /**
     * Finds a method.
     *
     * @param cn the class
     * @param name the name
     * @param desc the descriptor, or {@code null} for any
     * @return the method, or {@code null}
     */
    static MethodNode method(ClassNode cn, String name, String desc) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals(name) && (desc == null || m.desc.equals(desc))) {
                return m;
            }
        }
        return null;
    }

    /**
     * Finds a field.
     *
     * @param cn the class
     * @param name the name
     * @param desc the descriptor, or {@code null} for any
     * @return the field, or {@code null}
     */
    static FieldNode field(ClassNode cn, String name, String desc) {
        for (FieldNode f : cn.fields) {
            if (f.name.equals(name) && (desc == null || f.desc.equals(desc))) {
                return f;
            }
        }
        return null;
    }

    /**
     * Lists the methods of a class as {@code name+desc}.
     *
     * @param cn the class
     * @return the list, in class-file order
     */
    static List<String> methodKeys(ClassNode cn) {
        List<String> out = new ArrayList<>();
        for (MethodNode m : cn.methods) {
            out.add(m.name + m.desc);
        }
        return out;
    }

    /**
     * Lists the fields of a class as {@code name:desc}.
     *
     * @param cn the class
     * @return the list, in class-file order
     */
    static List<String> fieldKeys(ClassNode cn) {
        List<String> out = new ArrayList<>();
        for (FieldNode f : cn.fields) {
            out.add(f.name + ":" + f.desc);
        }
        return out;
    }

    /**
     * Lists the real instructions (no labels, line numbers or frames) of a method.
     *
     * @param m the method
     * @return the instructions
     */
    static List<AbstractInsnNode> real(MethodNode m) {
        List<AbstractInsnNode> out = new ArrayList<>();
        for (AbstractInsnNode i = m.instructions.getFirst(); i != null; i = i.getNext()) {
            if (i.getOpcode() >= 0) {
                out.add(i);
            }
        }
        return out;
    }

    /**
     * Describes the real instructions of a method, one short token each.
     *
     * @param m the method
     * @return the tokens
     */
    static List<String> opcodes(MethodNode m) {
        List<String> out = new ArrayList<>();
        for (AbstractInsnNode i : real(m)) {
            out.add(describe(i));
        }
        return out;
    }

    /**
     * Describes one instruction.
     *
     * @param i the instruction
     * @return a short token
     */
    static String describe(AbstractInsnNode i) {
        String op = org.objectweb.asm.util.Printer.OPCODES[i.getOpcode()];
        if (i instanceof MethodInsnNode) {
            MethodInsnNode mi = (MethodInsnNode) i;
            return op + " " + mi.owner + "." + mi.name + mi.desc;
        }
        if (i instanceof FieldInsnNode) {
            FieldInsnNode fi = (FieldInsnNode) i;
            return op + " " + fi.owner + "." + fi.name + ":" + fi.desc;
        }
        if (i instanceof LdcInsnNode) {
            return op + " " + ((LdcInsnNode) i).cst;
        }
        if (i instanceof TypeInsnNode) {
            return op + " " + ((TypeInsnNode) i).desc;
        }
        if (i instanceof IntInsnNode) {
            return op + " " + ((IntInsnNode) i).operand;
        }
        if (i instanceof InvokeDynamicInsnNode) {
            return op + " " + ((InvokeDynamicInsnNode) i).name;
        }
        return op;
    }

    /**
     * Removes from a class every call of {@code ensure} and {@code ensureField} of {@link
     * #STATIC_INIT} together with the instructions that push its arguments, which must stand
     * directly before it. Fails on any other call of that class. Also removes the calls of {@code
     * OutsideStatics}, which follow an access to a static field, with their arguments.
     *
     * @param cn the class, which is changed
     * @return the removed calls, sorted, one text each: the method, {@code ensure} or {@code
     *     ensureField}, the class with dots, {@code by name} if it is looked up with {@code
     *     Class.forName} and not loaded as a constant, and the field if there is one
     */
    static List<String> removeUseCalls(ClassNode cn) {
        List<String> out = new ArrayList<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode i : real(m)) {
                if (i instanceof MethodInsnNode
                        && ((MethodInsnNode) i).owner.equals(OUTSIDE_STATICS)) {
                    out.add(removeUseOfField(m, (MethodInsnNode) i));
                    continue;
                }
                if (!(i instanceof MethodInsnNode)
                        || !((MethodInsnNode) i).owner.equals(STATIC_INIT)) {
                    continue;
                }
                MethodInsnNode call = (MethodInsnNode) i;
                String field = "";
                List<AbstractInsnNode> added = new ArrayList<>();
                added.add(call);
                AbstractInsnNode at = call.getPrevious();
                String key = call.name + call.desc;
                if (key.equals("ensureField(Ljava/lang/Class;Ljava/lang/String;)V")) {
                    field = " " + (String) ((LdcInsnNode) at).cst;
                    added.add(at);
                    at = at.getPrevious();
                } else if (!key.equals("ensure(Ljava/lang/Class;)V")) {
                    throw new AssertionError("unknown call " + describe(call));
                }
                String type;
                if (at instanceof MethodInsnNode) {
                    if (!describe(at).equals(FOR_NAME)) {
                        throw new AssertionError("class pushed by " + describe(at));
                    }
                    added.add(at);
                    at = at.getPrevious();
                    type = (String) ((LdcInsnNode) at).cst + " by name";
                } else {
                    type = ((Type) ((LdcInsnNode) at).cst).getClassName();
                }
                added.add(at);
                for (AbstractInsnNode a : added) {
                    m.instructions.remove(a);
                }
                out.add(m.name + m.desc + " " + call.name + " " + type + field);
            }
        }
        Collections.sort(out);
        return out;
    }

    private static final String OUTSIDE_STATICS = "org/mpi_sws/jmc/runtime/OutsideStatics";

    /** The call that tells the runtime which object was read from a static field. */
    private static final String OUTSIDE_READ =
            "INVOKESTATIC " + OUTSIDE_STATICS + ".read(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V";

    /**
     * Removes the call that tells the runtime of an access to a static field, and what pushes its
     * arguments.
     */
    private static String removeUseOfField(MethodNode m, MethodInsnNode call) {
        AbstractInsnNode name = call.getPrevious();
        AbstractInsnNode owner = name.getPrevious();
        if (call.name.equals("read")) {
            AbstractInsnNode dup = owner.getPrevious();
            if (dup.getOpcode() != Opcodes.DUP) {
                throw new AssertionError("object pushed by " + describe(dup));
            }
            m.instructions.remove(dup);
        }
        m.instructions.remove(name);
        m.instructions.remove(owner);
        m.instructions.remove(call);
        return m.name + m.desc + " " + call.name + " "
                + ((String) ((LdcInsnNode) owner).cst).replace('/', '.') + " " + ((LdcInsnNode) name).cst;
    }

    /** The lookup of a class by its name. */
    static final String FOR_NAME =
            "INVOKESTATIC java/lang/Class.forName(Ljava/lang/String;)Ljava/lang/Class;";

    /** The call at the beginning of an initializer that runs once. */
    static final String ENTER =
            "INVOKESTATIC " + STATIC_INIT + ".enterRunOnce(Ljava/lang/Class;)V";

    /** The call at each end of an initializer that runs once. */
    static final String EXIT = "INVOKESTATIC " + STATIC_INIT + ".exitRunOnce()V";

    /**
     * Removes from a class the calls that tell the runtime that a static initializer runs once,
     * after checking where they are: only in {@code <clinit>}; {@link #ENTER} first; {@link
     * #EXIT} directly before every {@code RETURN} and nowhere else but in the added handler; that
     * handler catches everything, is the last one of the method, covers all code between the
     * first call and itself, and only calls {@link #EXIT} and throws on.
     *
     * @param cn the class, which is changed
     * @return the class that is passed to the first call, with dots, then {@code by name} if it
     *     is looked up with {@code Class.forName}, then whether the handler has a stack map
     *     frame; {@code null} if the class has none of the calls
     */
    static String removeRunOnce(ClassNode cn) {
        boolean found = false;
        for (MethodNode m : cn.methods) {
            List<String> ops = opcodes(m);
            if (ops.contains(ENTER) || ops.contains(EXIT)) {
                require(m.name.equals("<clinit>"), cn, "a call in " + m.name + ": " + ops);
                found = true;
            }
        }
        if (!found) {
            return null;
        }
        MethodNode m = method(cn, "<clinit>", "()V");
        List<AbstractInsnNode> code = real(m);
        List<String> ops = opcodes(m);
        List<AbstractInsnNode> added = new ArrayList<>();

        boolean byName = ops.get(1).equals(FOR_NAME);
        int body = byName ? 3 : 2;
        require(ops.get(body - 1).equals(ENTER), cn, "the first call is not first: " + ops);
        Object type = ((LdcInsnNode) code.get(0)).cst;
        String text = byName ? type + " by name" : ((Type) type).getClassName();
        added.addAll(code.subList(0, body));

        int exit = code.size() - 2;
        require(ops.get(exit).equals(EXIT) && ops.get(exit + 1).equals("ATHROW"), cn,
                "the handler is not at the end: " + ops);
        TryCatchBlockNode last = m.tryCatchBlocks.get(m.tryCatchBlocks.size() - 1);
        require(last.type == null, cn, "the last handler catches only " + last.type);
        require(nextReal(last.start) == code.get(body), cn, "the start of the range: " + ops);
        require(last.end == last.handler, cn, "the range ends before the handler");
        require(nextReal(last.handler) == code.get(exit), cn, "the handler: " + ops);
        boolean frame = false;
        for (AbstractInsnNode i = last.handler; i != code.get(exit); i = i.getNext()) {
            if (i instanceof FrameNode) {
                FrameNode f = (FrameNode) i;
                require(f.local.isEmpty(), cn, "locals in the frame: " + f.local);
                require(f.stack.equals(Collections.singletonList("java/lang/Throwable")), cn,
                        "stack in the frame: " + f.stack);
                frame = true;
                added.add(i);
            }
        }
        added.addAll(code.subList(exit, exit + 2));

        for (int k = body; k < exit; k++) {
            boolean isExit = ops.get(k).equals(EXIT);
            require(isExit == ops.get(k + 1).equals("RETURN"), cn, "calls at the end: " + ops);
            require(!ops.get(k).equals(ENTER), cn, "a second first call: " + ops);
            if (isExit) {
                added.add(code.get(k));
            }
        }
        require(!ops.get(body).equals("RETURN"), cn, "a return without a call: " + ops);

        for (AbstractInsnNode a : added) {
            m.instructions.remove(a);
        }
        m.tryCatchBlocks.remove(last);
        // The input has no labels that only the handler needs.
        for (LabelNode label : new LabelNode[] {last.start, last.handler}) {
            if (!isUsed(m, label)) {
                m.instructions.remove(label);
            }
        }
        return text + (frame ? ", frame" : ", no frame");
    }

    /** How the calls around the initializer of an enum begin. */
    private static final String ENUM_INITIALIZER =
            "INVOKESTATIC org/mpi_sws/jmc/runtime/JmcRefusal.enumInitializer";

    /**
     * Removes from an enum the calls that tell the runtime when its static initializer runs, after
     * checking where they are: one first, one directly before every {@code RETURN}, and one in a
     * handler at the end, which catches everything, is the last one, covers all code between the
     * first call and itself, and throws on.
     *
     * @param cn the class, which is changed; it has the calls
     */
    static void removeEnumInitializerCalls(ClassNode cn) {
        MethodNode m = method(cn, "<clinit>", "()V");
        List<AbstractInsnNode> code = real(m);
        List<String> ops = opcodes(m);
        String begins = ENUM_INITIALIZER + "Begins()V";
        String ends = ENUM_INITIALIZER + "Ends()V";
        int handler = code.size() - 2;
        require(ops.get(0).equals(begins), cn, "the first call is not first: " + ops);
        require(ops.lastIndexOf(begins) == 0, cn, "a second first call: " + ops);
        require(ops.get(handler).equals(ends) && ops.get(handler + 1).equals("ATHROW"), cn,
                "the handler is not at the end: " + ops);
        TryCatchBlockNode last = m.tryCatchBlocks.get(m.tryCatchBlocks.size() - 1);
        require(last.type == null && last.end == last.handler, cn, "the last handler");
        require(nextReal(last.start) == code.get(1), cn, "the start of the range: " + ops);
        require(nextReal(last.handler) == code.get(handler), cn, "the handler: " + ops);

        List<AbstractInsnNode> added = new ArrayList<>(code.subList(handler, handler + 2));
        added.add(code.get(0));
        for (AbstractInsnNode i = last.handler; i != code.get(handler); i = i.getNext()) {
            if (i instanceof FrameNode) {
                added.add(i);
            }
        }
        for (int k = 1; k < handler; k++) {
            boolean isEnd = ops.get(k).equals(ends);
            require(isEnd == ops.get(k + 1).equals("RETURN"), cn, "calls at the end: " + ops);
            if (isEnd) {
                added.add(code.get(k));
            }
        }
        for (AbstractInsnNode a : added) {
            m.instructions.remove(a);
        }
        m.tryCatchBlocks.remove(last);
        for (LabelNode label : new LabelNode[] {last.start, last.handler}) {
            if (!isUsed(m, label)) {
                m.instructions.remove(label);
            }
        }
    }

    /** The call before an access to a static field of an enum that is not final. */
    private static final String ENUM_STATIC_USED =
            "INVOKESTATIC org/mpi_sws/jmc/runtime/JmcRefusal"
                    + ".enumStaticUsed(Ljava/lang/String;Ljava/lang/String;)V";

    /**
     * Removes the calls that tell the runtime of an access to a static field of an enum that is
     * not final, and what pushes their arguments, after checking that each stands directly before
     * an access to the field that it names.
     *
     * @param cn the class, which is changed
     * @return for each call the method, the name of the called method, the class and the field,
     *     sorted
     */
    static List<String> removeEnumStaticCalls(ClassNode cn) {
        List<String> out = new ArrayList<>();
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode i : real(m)) {
                if (!(i instanceof MethodInsnNode) || !describe(i).equals(ENUM_STATIC_USED)) {
                    continue;
                }
                AbstractInsnNode field = i.getPrevious();
                AbstractInsnNode type = field.getPrevious();
                String name = (String) ((LdcInsnNode) field).cst;
                require(i.getNext() instanceof FieldInsnNode
                        && ((FieldInsnNode) i.getNext()).name.equals(name), cn,
                        "no access to " + name + " after the call");
                out.add(m.name + m.desc + " enumStaticUsed "
                        + ((LdcInsnNode) type).cst + " " + name);
                m.instructions.remove(type);
                m.instructions.remove(field);
                m.instructions.remove(i);
            }
        }
        Collections.sort(out);
        return out;
    }

    /**
     * Fails if a condition on a class does not hold.
     *
     * @param holds the condition
     * @param cn the class
     * @param problem what is wrong if it does not hold
     */
    private static void require(boolean holds, ClassNode cn, String problem) {
        if (!holds) {
            throw new AssertionError(cn.name + ": " + problem);
        }
    }

    /**
     * The first real instruction behind a node.
     *
     * @param node the node
     * @return the instruction, or {@code null}
     */
    private static AbstractInsnNode nextReal(AbstractInsnNode node) {
        AbstractInsnNode i = node.getNext();
        while (i != null && i.getOpcode() < 0) {
            i = i.getNext();
        }
        return i;
    }

    /**
     * Whether a jump, a switch, a line number, a frame, a handler or a local variable of a method
     * refers to a label.
     *
     * @param m the method
     * @param label the label
     * @return {@code true} if so
     */
    private static boolean isUsed(MethodNode m, LabelNode label) {
        for (TryCatchBlockNode b : m.tryCatchBlocks) {
            if (b.start == label || b.end == label || b.handler == label) {
                return true;
            }
        }
        if (m.localVariables != null) {
            for (LocalVariableNode v : m.localVariables) {
                if (v.start == label || v.end == label) {
                    return true;
                }
            }
        }
        for (AbstractInsnNode i = m.instructions.getFirst(); i != null; i = i.getNext()) {
            boolean used = false;
            if (i instanceof JumpInsnNode) {
                used = ((JumpInsnNode) i).label == label;
            } else if (i instanceof LineNumberNode) {
                used = ((LineNumberNode) i).start == label;
            } else if (i instanceof LookupSwitchInsnNode) {
                LookupSwitchInsnNode s = (LookupSwitchInsnNode) i;
                used = s.dflt == label || s.labels.contains(label);
            } else if (i instanceof TableSwitchInsnNode) {
                TableSwitchInsnNode s = (TableSwitchInsnNode) i;
                used = s.dflt == label || s.labels.contains(label);
            } else if (i instanceof FrameNode) {
                FrameNode f = (FrameNode) i;
                used = f.local.contains(label) || f.stack.contains(label);
            }
            if (used) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a class loads a class as a constant anywhere in its code.
     *
     * @param cn the class
     * @return {@code true} if so
     */
    static boolean loadsClassConstant(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode i : real(m)) {
                if (i instanceof LdcInsnNode && ((LdcInsnNode) i).cst instanceof Type) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The whole class as text: header, annotations, fields, methods, code, frames and debug
     * information. The maximum stack sizes are left out.
     *
     * @param cn the class, whose maximum stack sizes are set to 0
     * @return the text
     */
    static String text(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            m.maxStack = 0;
        }
        StringWriter text = new StringWriter();
        cn.accept(new TraceClassVisitor(null, new Textifier(), new PrintWriter(text)));
        return text.toString();
    }

    /**
     * Lists every instruction of a method that refers to a JMC class.
     *
     * @param m the method
     * @return the offending instructions, described
     */
    static List<String> jmcReferences(MethodNode m) {
        List<String> out = new ArrayList<>();
        for (AbstractInsnNode i : real(m)) {
            String owner = null;
            // Owners only: a store into the class's own field of a retyped (JMC) type is not a
            // reference to JMC code.
            if (i instanceof MethodInsnNode) {
                owner = ((MethodInsnNode) i).owner;
            } else if (i instanceof FieldInsnNode) {
                owner = ((FieldInsnNode) i).owner;
            } else if (i instanceof TypeInsnNode) {
                owner = ((TypeInsnNode) i).desc;
            } else if (i instanceof LdcInsnNode && ((LdcInsnNode) i).cst instanceof Type) {
                owner = ((Type) ((LdcInsnNode) i).cst).getInternalName();
            } else if (i instanceof InvokeDynamicInsnNode) {
                InvokeDynamicInsnNode d = (InvokeDynamicInsnNode) i;
                owner = d.bsm.getOwner();
            }
            if (owner != null && owner.contains(JMC_PREFIX)) {
                out.add(describe(i));
            }
        }
        return out;
    }

    /**
     * Lists every method invocation of a method.
     *
     * @param m the method
     * @return {@code owner.name desc} of each invocation, in order
     */
    static List<String> invocations(MethodNode m) {
        List<String> out = new ArrayList<>();
        for (AbstractInsnNode i : real(m)) {
            if (i instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) i;
                out.add(mi.owner + "." + mi.name + mi.desc);
            } else if (i instanceof InvokeDynamicInsnNode) {
                out.add("indy " + ((InvokeDynamicInsnNode) i).name);
            }
        }
        return out;
    }

    /**
     * Whether each call of a constructor of {@code ThreadPoolExecutor}
     * comes immediately after the runtime's refusal of it, and there is such a call.
     *
     * @param cn the class
     * @return {@code true} if so
     */
    static boolean refusesThreadPoolConstructor(ClassNode cn) {
        boolean found = false;
        for (MethodNode m : cn.methods) {
            List<String> ops = opcodes(m);
            for (int i = 0; i < ops.size(); i++) {
                String pool = "java/util/concurrent/ThreadPoolExecutor.<init>";
                if (!ops.get(i).startsWith("INVOKESPECIAL " + pool)) {
                    continue;
                }
                found = true;
                String refusal = JMC_PREFIX + "runtime/JmcRefusal.refuse(Ljava/lang/String;)V";
                if (i < 2
                        || !ops.get(i - 1).equals("INVOKESTATIC " + refusal)
                        || !ops.get(i - 2).startsWith(
                                "LDC new java.util.concurrent.ThreadPoolExecutor(")) {
                    return false;
                }
            }
        }
        return found;
    }

    /**
     * Positions, among the real instructions, of the accesses to a field.
     *
     * @param m the method
     * @param opcode {@code GETSTATIC} or {@code PUTSTATIC}
     * @param owner the field's owner
     * @param name the field's name
     * @param desc the field's descriptor
     * @return the positions
     */
    static List<Integer> accesses(MethodNode m, int opcode, String owner, String name, String desc) {
        List<Integer> out = new ArrayList<>();
        List<AbstractInsnNode> insns = real(m);
        for (int k = 0; k < insns.size(); k++) {
            AbstractInsnNode i = insns.get(k);
            if (i.getOpcode() == opcode && i instanceof FieldInsnNode) {
                FieldInsnNode fi = (FieldInsnNode) i;
                if (fi.owner.equals(owner) && fi.name.equals(name) && fi.desc.equals(desc)) {
                    out.add(k);
                }
            }
        }
        return out;
    }

    /**
     * Tells whether the static field access at a position carries its own event, exactly as the
     * read/write visitor emits it: for {@code GETSTATIC}, immediately after it {@code ACONST_NULL}
     * and three constants equal to this instruction's owner, name and descriptor, then {@code
     * JmcRuntimeUtils.readEventWithoutYield} (the object can be passed to {@code OutsideStatics.read}
     * before); for {@code PUTSTATIC}, a {@code DUP}/{@code DUP2}
     * immediately before it and, after it (past an optional boxing {@code valueOf}), {@code
     * ACONST_NULL; SWAP}, the three constants, then {@code JmcRuntimeUtils.writeEventWithoutYield}.
     * An event of a neighbouring access, even of a field with the same name, does not count.
     *
     * @param m the method
     * @param pos the position among the real instructions
     * @param name the field's name (checked against the instruction)
     * @return {@code true} if instrumented
     */
    static boolean instrumentedAt(MethodNode m, int pos, String name) {
        List<AbstractInsnNode> insns = real(m);
        AbstractInsnNode at = insns.get(pos);
        if (!(at instanceof FieldInsnNode) || !((FieldInsnNode) at).name.equals(name)) {
            throw new IllegalArgumentException("no access of " + name + " at " + pos + ": " + describe(at));
        }
        FieldInsnNode f = (FieldInsnNode) at;
        if (f.getOpcode() == Opcodes.GETSTATIC) {
            // GETSTATIC; [DUP; LDC owner; LDC name; INVOKESTATIC OutsideStatics.read]; ACONST_NULL;
            // LDC owner; LDC name; LDC desc; INVOKESTATIC readEventWithoutYield
            int k = pos + 1;
            if (isOp(insns, k, Opcodes.DUP)
                    && k + 3 < insns.size()
                    && insns.get(k + 1) instanceof LdcInsnNode
                    && f.owner.equals(((LdcInsnNode) insns.get(k + 1)).cst)
                    && insns.get(k + 2) instanceof LdcInsnNode
                    && f.name.equals(((LdcInsnNode) insns.get(k + 2)).cst)
                    && describe(insns.get(k + 3)).equals(OUTSIDE_READ)) {
                k += 4;
            }
            return isOp(insns, k, Opcodes.ACONST_NULL)
                    && eventArgsAndCall(insns, k + 1, f, "readEventWithoutYield");
        }
        if (f.getOpcode() == Opcodes.PUTSTATIC) {
            // DUP|DUP2; PUTSTATIC; [boxing valueOf]; ACONST_NULL; SWAP; LDC owner; LDC name; LDC desc;
            // INVOKESTATIC writeEventWithoutYield
            int dup = Type.getType(f.desc).getSize() == 2 ? Opcodes.DUP2 : Opcodes.DUP;
            if (!isOp(insns, pos - 1, dup)) {
                return false;
            }
            int k = pos + 1;
            if (k < insns.size() && insns.get(k) instanceof MethodInsnNode
                    && ((MethodInsnNode) insns.get(k)).owner.startsWith("java/lang/")
                    && ((MethodInsnNode) insns.get(k)).name.equals("valueOf")) {
                k++;
            }
            return isOp(insns, k, Opcodes.ACONST_NULL) && isOp(insns, k + 1, Opcodes.SWAP)
                    && eventArgsAndCall(insns, k + 2, f, "writeEventWithoutYield");
        }
        throw new IllegalArgumentException("not a static access: " + describe(at));
    }

    /**
     * Whether the instruction at a position has an opcode.
     *
     * @param insns the real instructions
     * @param k the position
     * @param opcode the opcode
     * @return {@code true} if it exists and has the opcode
     */
    private static boolean isOp(List<AbstractInsnNode> insns, int k, int opcode) {
        return k >= 0 && k < insns.size() && insns.get(k).getOpcode() == opcode;
    }

    /**
     * Whether, from a position, the instructions are {@code LDC owner; LDC name; LDC desc} of the
     * given field followed by the given {@code JmcRuntimeUtils} call.
     *
     * @param insns the real instructions
     * @param k the position of the first {@code LDC}
     * @param f the field access
     * @param method the event method's name
     * @return {@code true} if so
     */
    private static boolean eventArgsAndCall(List<AbstractInsnNode> insns, int k, FieldInsnNode f, String method) {
        if (k + 3 >= insns.size()) {
            return false;
        }
        String[] want = {f.owner, f.name, f.desc};
        for (int j = 0; j < 3; j++) {
            AbstractInsnNode i = insns.get(k + j);
            if (!(i instanceof LdcInsnNode) || !want[j].equals(((LdcInsnNode) i).cst)) {
                return false;
            }
        }
        AbstractInsnNode c = insns.get(k + 3);
        return c instanceof MethodInsnNode && ((MethodInsnNode) c).owner.equals(RUNTIME_UTILS)
                && ((MethodInsnNode) c).name.equals(method);
    }

    /**
     * Tells whether a method carries any field-event call or any constant equal to a field name.
     *
     * @param m the method
     * @param name the field's name
     * @return {@code true} if such a call and constant exist anywhere in the method
     */
    static boolean anyEventFor(MethodNode m, String name) {
        boolean call = false;
        boolean nameConst = false;
        for (AbstractInsnNode i : real(m)) {
            if (i instanceof MethodInsnNode && ((MethodInsnNode) i).owner.equals(RUNTIME_UTILS)
                    && ((MethodInsnNode) i).name.toLowerCase().contains("event")) {
                call = true;
            }
            if (i instanceof LdcInsnNode && name.equals(((LdcInsnNode) i).cst)) {
                nameConst = true;
            }
        }
        return call && nameConst;
    }

    /**
     * Reads the stores of a reset method: for each {@code PUTSTATIC} of the class, the constant
     * stored by the instruction just before it.
     *
     * @param m the reset method
     * @param owner the class
     * @return {@code name:desc} to the stored constant ({@link #NULL} for {@code null}); a store
     *     repeated twice maps to the string {@code "TWICE"}; a store not preceded by a constant
     *     maps to the string {@code "NOT-A-CONSTANT"}
     */
    static Map<String, Object> resetStores(MethodNode m, String owner) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<AbstractInsnNode> insns = real(m);
        for (int k = 0; k < insns.size(); k++) {
            AbstractInsnNode i = insns.get(k);
            if (i.getOpcode() == Opcodes.PUTSTATIC) {
                FieldInsnNode fi = (FieldInsnNode) i;
                String key = (fi.owner.equals(owner) ? "" : fi.owner + ".") + fi.name + ":" + fi.desc;
                Object v = k == 0 ? "NOT-A-CONSTANT" : constant(insns.get(k - 1));
                out.put(key, out.containsKey(key) ? "TWICE" : v);
            }
        }
        return out;
    }

    /**
     * The constant pushed by an instruction.
     *
     * @param i the instruction
     * @return the boxed constant, {@link #NULL}, or {@code "NOT-A-CONSTANT"}
     */
    static Object constant(AbstractInsnNode i) {
        int op = i.getOpcode();
        if (i instanceof LdcInsnNode) {
            return ((LdcInsnNode) i).cst;
        }
        if (i instanceof IntInsnNode && (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH)) {
            return ((IntInsnNode) i).operand;
        }
        if (i instanceof InsnNode) {
            if (op == Opcodes.ACONST_NULL) {
                return NULL;
            }
            if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) {
                return op - Opcodes.ICONST_0;
            }
            if (op == Opcodes.LCONST_0 || op == Opcodes.LCONST_1) {
                return (long) (op - Opcodes.LCONST_0);
            }
            if (op >= Opcodes.FCONST_0 && op <= Opcodes.FCONST_2) {
                return (float) (op - Opcodes.FCONST_0);
            }
            if (op == Opcodes.DCONST_0 || op == Opcodes.DCONST_1) {
                return (double) (op - Opcodes.DCONST_0);
            }
        }
        return "NOT-A-CONSTANT";
    }

    /**
     * A loader that defines the given class files itself and delegates everything else to the
     * test class loader (which sees core and the JMC runtime).
     */
    static final class BytesLoader extends ClassLoader {
        /** Class files by binary name. */
        private final Map<String, byte[]> classes;

        /**
         * Creates the loader.
         *
         * @param classes class files by binary name
         */
        BytesLoader(Map<String, byte[]> classes) {
            super(StaticsAsm.class.getClassLoader());
            this.classes = new HashMap<>(classes);
        }

        /** {@inheritDoc} */
        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c == null && classes.containsKey(name)) {
                    byte[] b = classes.get(name);
                    c = defineClass(name, b, 0, b.length);
                }
                if (c == null) {
                    return super.loadClass(name, resolve);
                }
                if (resolve) {
                    resolveClass(c);
                }
                return c;
            }
        }
    }

    /**
     * Defines, links (verifies) and physically initializes a class from bytes.
     *
     * @param binaryName the binary name
     * @param bytes the class file
     * @param others further class files the class needs, by binary name
     * @return the class
     * @throws ClassNotFoundException never for a well-formed input
     */
    static Class<?> load(String binaryName, byte[] bytes, Map<String, byte[]> others)
            throws ClassNotFoundException {
        Map<String, byte[]> all = new HashMap<>(others);
        all.put(binaryName, bytes);
        return Class.forName(binaryName, true, new BytesLoader(all));
    }
}
