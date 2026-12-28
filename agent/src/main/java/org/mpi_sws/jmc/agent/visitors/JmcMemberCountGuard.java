package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Refuses a class that would be emitted with more fields or methods than a class file can hold.
 *
 * <p>A class file stores its number of fields and its number of methods in two bytes each. The
 * class writer does not check these numbers: beyond 65535 it writes a truncated count, and the
 * result is not a class file of the class that was visited. The instrumentation adds methods to a
 * class, so a class that is valid as received can cross the limit. This visitor is placed
 * directly above the class writer, counts what reaches it, and throws at the end of the class if
 * either number is too large.
 */
public class JmcMemberCountGuard extends ClassVisitor {

    /** The largest number of fields, and of methods, that a class file can declare. */
    public static final int MAX_MEMBERS = 0xFFFF;

    /** The internal name of the visited class, for the message of the exception. */
    private String className;

    /** The number of fields that reached the class writer. */
    private int fields;

    /** The number of methods that reached the class writer. */
    private int methods;

    /**
     * Creates the guard.
     *
     * @param classVisitor the class writer, or the visitor in front of it
     */
    public JmcMemberCountGuard(ClassVisitor classVisitor) {
        super(Opcodes.ASM9, classVisitor);
    }

    /** Remembers the name of the class. */
    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        className = name;
        super.visit(version, access, name, signature, superName, interfaces);
    }

    /** Counts the field. */
    @Override
    public FieldVisitor visitField(
            int access, String name, String descriptor, String signature, Object value) {
        fields++;
        return super.visitField(access, name, descriptor, signature, value);
    }

    /** Counts the method. */
    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        methods++;
        return super.visitMethod(access, name, descriptor, signature, exceptions);
    }

    /**
     * Checks both numbers.
     *
     * @throws TooManyMembersException if the class has more than {@link #MAX_MEMBERS} fields or
     *     more than {@link #MAX_MEMBERS} methods
     */
    @Override
    public void visitEnd() {
        if (fields > MAX_MEMBERS) {
            throw new TooManyMembersException(className, "fields", fields);
        }
        if (methods > MAX_MEMBERS) {
            throw new TooManyMembersException(className, "methods", methods);
        }
        super.visitEnd();
    }

    /** Thrown when the instrumented class would declare more members than a class file allows. */
    public static final class TooManyMembersException extends RuntimeException {

        /** The version of the serialized form. */
        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param className the internal name of the class
         * @param kind {@code "fields"} or {@code "methods"}
         * @param count the number of members of that kind after the instrumentation
         */
        public TooManyMembersException(String className, String kind, int count) {
            super(
                    "Class "
                            + className
                            + " would have "
                            + count
                            + " "
                            + kind
                            + " after the instrumentation; a class file holds at most "
                            + MAX_MEMBERS);
        }
    }
}
