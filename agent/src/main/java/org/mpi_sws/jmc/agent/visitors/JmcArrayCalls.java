package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.HashSet;
import java.util.Set;

/**
 * Replaces the calls of methods of the JDK that use the elements of an array of their caller by calls of
 * {@code JmcArrayMethods}, which reports what they do.
 */
final class JmcArrayCalls {

    private static final String METHODS = "org/mpi_sws/jmc/runtime/JmcArrayMethods";
    private static final String ARRAYS = "org/mpi_sws/jmc/runtime/JmcArrays";
    private static final String GET_CHARS = "(II[CI)V";
    private static final String TO_ARRAY = "([Ljava/lang/Object;)[Ljava/lang/Object;";

    /** The methods of {@code java.util.Arrays} that are replaced, with their descriptors. */
    private static final Set<String> OF_ARRAYS = new HashSet<>();

    static {
        String object = "Ljava/lang/Object;";
        for (String e : new String[] {"I", "J", "F", "D", "C", "S", "B", "Z", object}) {
            OF_ARRAYS.add("fill([" + e + e + ")V");
            OF_ARRAYS.add("fill([" + e + "II" + e + ")V");
            OF_ARRAYS.add("copyOf([" + e + "I)[" + e);
            OF_ARRAYS.add("copyOfRange([" + e + "II)[" + e);
            OF_ARRAYS.add("equals([" + e + "[" + e + ")Z");
            OF_ARRAYS.add("hashCode([" + e + ")I");
            OF_ARRAYS.add("toString([" + e + ")Ljava/lang/String;");
            if (!e.equals("Z")) {
                OF_ARRAYS.add("sort([" + e + ")V");
                OF_ARRAYS.add("sort([" + e + "II)V");
            }
        }
        OF_ARRAYS.add("copyOf([" + object + "ILjava/lang/Class;)[" + object);
        OF_ARRAYS.add("copyOfRange([" + object + "IILjava/lang/Class;)[" + object);
        OF_ARRAYS.add("sort([" + object + "Ljava/util/Comparator;)V");
        OF_ARRAYS.add("setAll([" + object + "Ljava/util/function/IntFunction;)V");
        OF_ARRAYS.add("setAll([ILjava/util/function/IntUnaryOperator;)V");
        OF_ARRAYS.add("setAll([JLjava/util/function/IntToLongFunction;)V");
        OF_ARRAYS.add("setAll([DLjava/util/function/IntToDoubleFunction;)V");
        OF_ARRAYS.add("sort([" + object + "IILjava/util/Comparator;)V");
    }

    private JmcArrayCalls() {}

    /**
     * Emits the replacement of a call, if there is one.
     *
     * @param mv receives the instructions
     * @param hierarchy knows which classes are of a library, or {@code null}
     * @return whether the call is replaced; otherwise the caller has to emit it
     */
    static boolean replace(
            MethodVisitor mv,
            ClassHierarchy hierarchy,
            int opcode,
            String owner,
            String name,
            String descriptor) {
        if (opcode == Opcodes.INVOKESPECIAL) {
            if (owner.equals("java/lang/String")
                    && name.equals("<init>")
                    && (descriptor.equals("([C)V") || descriptor.equals("([B)V"))) {
                call(mv, "readAll", "(Ljava/lang/Object;)Ljava/lang/Object;");
                mv.visitTypeInsn(Opcodes.CHECKCAST, descriptor.substring(1, 3));
            }
            return false;
        }
        if (opcode == Opcodes.INVOKESTATIC) {
            if (owner.equals("java/util/Arrays") && OF_ARRAYS.contains(name + descriptor)
                    || owner.equals("java/lang/System") && name.equals("arraycopy")) {
                call(mv, name, descriptor);
                return true;
            }
            if (owner.equals("java/lang/String")
                    && (name.equals("valueOf") || name.equals("copyValueOf"))
                    && descriptor.equals("([C)Ljava/lang/String;")) {
                call(mv, "valueOf", descriptor);
                return true;
            }
            return false;
        }
        if (owner.startsWith("[") && name.equals("clone")) {
            call(mv, "clone", "(Ljava/lang/Object;)Ljava/lang/Object;");
            return true;
        }
        if (name.equals("getChars")
                && descriptor.equals(GET_CHARS)
                && (owner.equals("java/lang/String")
                        || owner.equals("java/lang/StringBuilder")
                        || owner.equals("java/lang/StringBuffer"))) {
            call(mv, name, "(Ljava/lang/CharSequence;" + GET_CHARS.substring(1));
            return true;
        }
        if (name.equals("toArray")
                && descriptor.equals(TO_ARRAY)
                && (hierarchy == null
                        ? owner.startsWith("java/util/")
                        : hierarchy.extendsReplaced(owner, "java/util/Collection")
                                && hierarchy.isOfLibrary(owner, name, descriptor))) {
            call(mv, name, "(Ljava/util/Collection;" + TO_ARRAY.substring(1));
            return true;
        }
        return false;
    }

    /**
     * Whether a call can give the elements of an array of the program to code that reports no accesses.
     *
     * @param hierarchy knows which classes are of a library, or {@code null}
     * @param replaced whether {@link #replace} was asked for the call: it has then reported the reads of
     *     the constructors of a string. Not so for a method reference and in a class that is left as it is
     * @param freshLast whether the last argument is an array that the instructions just before the call
     *     have made, as for a method with a variable number of arguments; no other code has it
     */
    static boolean isUnknown(
            ClassHierarchy hierarchy,
            String owner,
            String name,
            String descriptor,
            boolean replaced,
            boolean freshLast) {
        if (owner.equals(JmcUnmodelledVisitor.FIELD_ACCESS) && name.equals("invokeWithArguments")) {
            // stands for the call of the handle, which reads the array
            return !freshLast && descriptor.contains("[");
        }
        if (owner.startsWith("[") || owner.startsWith("org/mpi_sws/jmc/")) {
            return false;
        }
        if (replaced
                && owner.equals("java/lang/String")
                && (descriptor.equals("([C)V") || descriptor.equals("([B)V"))) {
            return false;
        }
        if (replaced && isCopyOfVector(hierarchy, owner, name, descriptor)) {
            return false;
        }
        if (owner.equals("kotlin/enums/EnumEntriesKt")) {
            // gets the array of the constants of an enum, which nothing changes
            return false;
        }
        boolean takesArray =
                isUserOfObjects(owner, name)
                        || !replaced && owner.equals("java/lang/System") && name.equals("arraycopy")
                        || !freshLast && isScalaWrapper(owner, name);
        Type[] arguments = Type.getArgumentTypes(descriptor);
        for (int i = 0; i < arguments.length; i++) {
            takesArray |=
                    arguments[i].getSort() == Type.ARRAY
                            && !(freshLast && i == arguments.length - 1);
        }
        return takesArray
                && (hierarchy == null
                        ? owner.startsWith("java/")
                        // A method that no class file shows, such as those of a VarHandle, is unknown too.
                        : !hierarchy.isRewritten(owner, name, descriptor));
    }

    /**
     * Whether a call in an instrumented class is {@code copyInto} of a replaced vector, which reports the
     * writes, also if a class of the program inherits it. The JDK's own vector is refused there.
     */
    static boolean isCopyOfVector(
            ClassHierarchy hierarchy, String owner, String name, String descriptor) {
        if (!name.equals("copyInto") || !descriptor.equals("([Ljava/lang/Object;)V")) {
            return false;
        }
        String declaring =
                hierarchy == null ? null : hierarchy.declaring(owner, name, descriptor);
        return ModelledClasses.isVector(declaring == null ? owner : declaring);
    }

    /**
     * Emits, before a call of a method of Scala's library, a note for each argument that is an array when
     * the program runs. The descriptor does not show it: Scala compiles the type {@code Array[T]} to
     * {@code Object}.
     *
     * @param mv receives the instructions
     * @param hierarchy knows which classes are of a library, or {@code null}
     * @param freshLast whether only this call has the last argument
     * @return whether anything was emitted
     */
    static boolean noteObjects(
            MethodVisitor mv,
            ClassHierarchy hierarchy,
            String owner,
            String name,
            String descriptor,
            boolean freshLast) {
        if (!descriptor.contains("Ljava/lang/Object;")) {
            return false;
        }
        // A class of the program can inherit the method.
        String found = hierarchy == null ? null : hierarchy.declaring(owner, name, descriptor);
        String declaring = found == null ? owner : found;
        if (!declaring.startsWith("scala/")
                || isHolder(declaring, name)
                || hierarchy != null && hierarchy.isRewritten(owner, name, descriptor)) {
            return false;
        }
        String method =
                declaring.replace('/', '.') + (name.equals("<init>") ? "" : "." + name);
        Type[] arguments = Type.getArgumentTypes(descriptor);
        boolean noted = false;
        int above = 0;
        for (int i = arguments.length - 1; i >= 0; i--) {
            if (arguments[i].getDescriptor().equals("Ljava/lang/Object;")
                    && !(freshLast && above == 0)) {
                if (above > 2) {
                    // Too deep in the stack to look at it.
                    mv.visitLdcInsn(method);
                    mv.visitMethodInsn(
                            Opcodes.INVOKESTATIC, ARRAYS, "notTrackedIn", "(Ljava/lang/String;)V", false);
                    return true;
                }
                if (above == 0) {
                    mv.visitInsn(Opcodes.DUP);
                } else if (above == 1) {
                    mv.visitInsn(Opcodes.DUP2);
                    mv.visitInsn(Opcodes.POP);
                } else {
                    mv.visitInsn(Opcodes.DUP2_X1);
                    mv.visitInsn(Opcodes.POP2);
                    mv.visitInsn(Opcodes.DUP_X2);
                }
                mv.visitLdcInsn(method);
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        ARRAYS,
                        "notTrackedIfArray",
                        "(Ljava/lang/Object;Ljava/lang/String;)V",
                        false);
                noted = true;
            }
            above += arguments[i].getSize();
        }
        return noted;
    }

    /** Whether the method uses no element of an array: it holds it, compares it, or calls the program. */
    private static boolean isHolder(String owner, String name) {
        return owner.matches("scala/(Some|Option|Tuple\\d+)\\$?")
                || owner.matches("scala/(Function\\d+|PartialFunction)")
                || owner.matches("scala/runtime/(BoxesRunTime|\\w*Ref)")
                || owner.startsWith("scala/Predef$ArrowAssoc")
                || owner.equals("scala/Predef$") && name.equals("ArrowAssoc");
    }

    /** Whether Scala's library puts an array of a type that the compiler does not know into a collection. */
    private static boolean isScalaWrapper(String owner, String name) {
        return switch (owner) {
            case "scala/Predef$" -> name.equals("genericArrayOps") || name.equals("genericWrapArray");
            case "scala/runtime/ScalaRunTime$", "scala/LowPriorityImplicits" ->
                    name.equals("genericWrapArray");
            default -> false;
        };
    }

    /** Whether a call gives a new array of the constants of an enum. */
    static boolean isValues(
            ClassHierarchy hierarchy, int opcode, String owner, String name, String descriptor) {
        return opcode == Opcodes.INVOKESTATIC
                && name.equals("values")
                && descriptor.equals("()[L" + owner + ";")
                && hierarchy != null
                && hierarchy.extendsReplaced(owner, "java/lang/Enum");
    }

    /** Whether a call gives an array that no other code has. */
    static boolean makesArray(
            ClassHierarchy hierarchy, int opcode, String owner, String name, String descriptor) {
        return switch (owner) {
            case "java/util/Arrays" -> name.equals("copyOf") || name.equals("copyOfRange");
            case "java/lang/String" ->
                    name.equals("getBytes") && descriptor.endsWith("[B")
                            || name.equals("toCharArray")
                            || name.equals("split");
            default ->
                    owner.startsWith("[") && name.equals("clone")
                            || isValues(hierarchy, opcode, owner, name, descriptor);
        };
    }

    /** Whether a method that gets an array can still have it when it has returned; if in doubt, it can. */
    static boolean keepsArray(String owner, String name) {
        return switch (owner) {
            case "java/util/List", "java/util/Set" -> !name.equals("of");
            case "java/util/Map" -> !name.equals("ofEntries");
            case "java/lang/String", "java/lang/System", "java/lang/reflect/Array" -> false;
            case "java/util/Arrays" -> name.equals("asList")
                            || name.equals("spliterator")
                            || name.equals("stream");
            default -> true;
        };
    }

    /** Whether the method uses the elements of an array that it gets as an object, or in another array. */
    private static boolean isUserOfObjects(String owner, String name) {
        return switch (owner) {
            case "java/lang/reflect/Array" ->
                    name.startsWith("get") && !name.equals("getLength") || name.startsWith("set");
            case "java/util/Arrays" -> name.startsWith("deep");
            case "java/util/Objects" -> name.equals("deepEquals");
            case "java/io/ObjectOutputStream" ->
                    name.equals("writeObject") || name.equals("writeUnshared");
            case "scala/runtime/ScalaRunTime$" ->
                    name.startsWith("array_") && !name.equals("array_length");
            case "scala/Array$" -> name.equals("copy") || name.equals("slowcopy") || name.equals("concat");
            default -> false;
        };
    }

    private static void call(MethodVisitor mv, String name, String descriptor) {
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, METHODS, name, descriptor, false);
    }
}
