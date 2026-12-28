package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.function.Consumer;

/**
 * Class files built by hand for shapes javac never emits: a {@code ConstantValue} on a non-final
 * static, a {@code ConstantValue} final overwritten by {@code <clinit>}, hostile {@code
 * $assertionsDisabled} fields, two fields of one name, writes of finals outside {@code <clinit>},
 * several returns, old class-file versions.
 *
 * <p>All live in the package {@code org.mpi_sws.jmcagentfixtures.hand}, which is in the agent's
 * scope in these tests. Branches merge only primitive types, so no frame computation has to load
 * a fixture class.
 */
final class HandStatics {

    /** Internal package prefix of the hand-built fixtures. */
    static final String PKG = "org/mpi_sws/jmcagentfixtures/hand/";

    /** Name of the assertion-status field. */
    static final String AD = "$assertionsDisabled";

    /** Not instantiable. */
    private HandStatics() {}

    /** A class file under construction. */
    static final class Builder {
        /** The writer. */
        final ClassWriter cw;

        /** Internal name. */
        final String name;

        /**
         * Starts a class with a public no-argument constructor.
         *
         * @param simpleName the simple name, placed in {@link #PKG}
         * @param version the class-file version
         */
        Builder(String simpleName, int version) {
            this(PKG + simpleName, version, "java/lang/Object");
        }

        /**
         * Starts a class with a given internal name and superclass, and a public no-argument
         * constructor calling the superclass's.
         *
         * @param internalName the internal name (any package, the unnamed one included)
         * @param version the class-file version
         * @param superName the internal name of the superclass
         */
        Builder(String internalName, int version, String superName) {
            this.name = internalName;
            this.cw = writer(version);
            cw.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, name, null, superName, null);
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", "()V", false);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }

        /**
         * Starts a class file without any member.
         *
         * @param access the access flags of the class or interface
         * @param simpleName the simple name, placed in {@link #PKG}
         * @param version the class-file version
         * @param superName the internal name of the superclass
         */
        Builder(int access, String simpleName, int version, String superName) {
            this.name = PKG + simpleName;
            this.cw = writer(version);
            cw.visit(version, access, name, null, superName, null);
        }

        /**
         * A writer that loads no class to compute a frame. Class files older than version 50 have
         * no frames.
         *
         * @param version the class-file version
         * @return the writer
         */
        private static ClassWriter writer(int version) {
            boolean frames = (version & 0xFFFF) >= Opcodes.V1_6;
            return new ClassWriter(
                    frames ? ClassWriter.COMPUTE_FRAMES : ClassWriter.COMPUTE_MAXS) {
                @Override
                protected String getCommonSuperClass(String a, String b) {
                    return "java/lang/Object";
                }
            };
        }

        /**
         * Adds the annotation {@link JmcIgnoreInstrumentation}.
         *
         * @return this
         */
        Builder ignore() {
            String desc = Type.getDescriptor(JmcIgnoreInstrumentation.class);
            cw.visitAnnotation(desc, true).visitEnd();
            return this;
        }

        /**
         * Adds a field.
         *
         * @param access access flags
         * @param fname name
         * @param desc descriptor
         * @param value the {@code ConstantValue}, or {@code null}
         * @return this
         */
        Builder field(int access, String fname, String desc, Object value) {
            cw.visitField(access, fname, desc, null, value).visitEnd();
            return this;
        }

        /**
         * Adds a static method; the body is emitted by the consumer, which must end it with a
         * return.
         *
         * @param mname name
         * @param desc descriptor
         * @param body emits the code
         * @return this
         */
        Builder staticMethod(String mname, String desc, Consumer<MethodVisitor> body) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, mname, desc, null, null);
            mv.visitCode();
            body.accept(mv);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            return this;
        }

        /**
         * Adds the static initializer.
         *
         * @param body emits the code, ending with a return
         * @return this
         */
        Builder clinit(Consumer<MethodVisitor> body) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            mv.visitCode();
            body.accept(mv);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
            return this;
        }

        /**
         * Adds a static getter {@code name()} returning a static field of this class.
         *
         * @param mname the getter's name
         * @param fname the field
         * @param desc the field's descriptor
         * @return this
         */
        Builder getter(String mname, String fname, String desc) {
            Type t = Type.getType(desc);
            return staticMethod(mname, "()" + desc, mv -> {
                mv.visitFieldInsn(Opcodes.GETSTATIC, name, fname, desc);
                mv.visitInsn(t.getOpcode(Opcodes.IRETURN));
            });
        }

        /**
         * Finishes the class.
         *
         * @return the class file
         */
        byte[] bytes() {
            cw.visitEnd();
            return cw.toByteArray();
        }

        /**
         * Binary name.
         *
         * @return the binary name
         */
        String binary() {
            return name.replace('/', '.');
        }
    }

    /**
     * Emits javac's assertion-status sequence.
     *
     * @param mv the method
     * @param owner the class whose field is assigned
     * @param loaded the class constant loaded
     * @param start a label placed before the first instruction, or {@code null}
     * @param mid a label placed on {@code iconst_0}, or {@code null}
     */
    static void prologue(MethodVisitor mv, String owner, String loaded, Label start, Label mid) {
        Label l1 = mid != null ? mid : new Label();
        Label l2 = new Label();
        if (start != null) {
            mv.visitLabel(start);
        }
        mv.visitLdcInsn(Type.getObjectType(loaded));
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "desiredAssertionStatus", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, l1);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, l2);
        mv.visitLabel(l1);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitLabel(l2);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, AD, "Z");
    }

    /** Access flags of javac's assertion-status field. */
    static final int AD_FLAGS = Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;

    /**
     * Stores an int constant into a static int field.
     *
     * @param mv the method
     * @param owner the class
     * @param f the field
     * @param v the value
     */
    static void putInt(MethodVisitor mv, String owner, String f, int v) {
        mv.visitLdcInsn(v);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, f, "I");
    }

    /**
     * Stores a new {@code Object} into a static field.
     *
     * @param mv the method
     * @param owner the class
     * @param f the field
     */
    static void putNewObject(MethodVisitor mv, String owner, String f) {
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/Object");
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, owner, f, "Ljava/lang/Object;");
    }

    /**
     * A non-final static {@code int N} with {@code ConstantValue 42} and no initializer, plus a
     * getter.
     *
     * @return the builder, finished
     */
    static Builder nonFinalConstantValue() {
        Builder b = new Builder("NonFinalConstantValue", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "N", "I", 42);
        b.getter("getN", "N", "I");
        return b;
    }

    /**
     * A {@code static final int K} with {@code ConstantValue 1} that {@code <clinit>} overwrites
     * with 2, plus a getter.
     *
     * @return the builder
     */
    static Builder finalConstantOverwritten() {
        Builder b = new Builder("FinalConstantOverwritten", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "K", "I", 1);
        b.clinit(mv -> {
            putInt(mv, b.name, "K", 2);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getK", "K", "I");
        return b;
    }

    /**
     * A {@code static final int K} with {@code ConstantValue 3}, never written, and a {@code
     * getstatic} of it (javac would inline the read).
     *
     * @return the builder
     */
    static Builder constantRead() {
        Builder b = new Builder("ConstantRead", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "K", "I", 3);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "counter", "I", null);
        b.getter("getK", "K", "I");
        b.getter("getCounter", "counter", "I");
        return b;
    }

    /**
     * Two fields named {@code X}: {@code static final int} with {@code ConstantValue 5} (a
     * constant) and {@code static final Object} written in {@code <clinit>}; a getter for each.
     *
     * @return the builder
     */
    static Builder twoFieldsOneName() {
        Builder b = new Builder("TwoFieldsOneName", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "X", "I", 5);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "X", "Ljava/lang/Object;", null);
        b.clinit(mv -> {
            putNewObject(mv, b.name, "X");
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getXi", "X", "I");
        b.getter("getXo", "X", "Ljava/lang/Object;");
        return b;
    }

    /**
     * The exact assertion-status sequence, loading a given class constant, then {@code counter = 1}.
     *
     * @param simpleName the class's simple name
     * @param loaded the internal name of the class constant the sequence loads, or {@code null}
     *     for the class itself
     * @param fieldAccess the field's access flags
     * @param constantValue the field's {@code ConstantValue}, or {@code null}
     * @return the builder
     */
    static Builder assertion(String simpleName, String loaded, int fieldAccess, Object constantValue) {
        Builder b = new Builder(simpleName, Opcodes.V17);
        b.field(fieldAccess, AD, "Z", constantValue);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "counter", "I", null);
        b.clinit(mv -> {
            prologue(mv, b.name, loaded == null ? b.name : loaded, null, null);
            putInt(mv, b.name, "counter", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getAd", AD, "Z");
        return b;
    }

    /**
     * The sequence, then a second write of {@code $assertionsDisabled} in {@code <clinit>}.
     *
     * @return the builder
     */
    static Builder assertionWrittenTwice() {
        Builder b = new Builder("AssertWrittenTwice", Opcodes.V17);
        b.field(AD_FLAGS, AD, "Z", null);
        b.clinit(mv -> {
            prologue(mv, b.name, b.name, null, null);
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitFieldInsn(Opcodes.PUTSTATIC, b.name, AD, "Z");
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getAd", AD, "Z");
        return b;
    }

    /**
     * Another write first, then the sequence.
     *
     * @return the builder
     */
    static Builder assertionWrittenLate() {
        Builder b = new Builder("AssertWrittenLate", Opcodes.V17);
        b.field(AD_FLAGS, AD, "Z", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "counter", "I", null);
        b.clinit(mv -> {
            putInt(mv, b.name, "counter", 1);
            prologue(mv, b.name, b.name, null, null);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getAd", AD, "Z");
        return b;
    }

    /**
     * The sequence, then a loop that jumps back to its {@code iconst_0} once.
     *
     * @return the builder
     */
    static Builder assertionJumpedInto() {
        Builder b = new Builder("AssertJumpedInto", Opcodes.V17);
        b.field(AD_FLAGS, AD, "Z", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "counter", "I", null);
        b.clinit(mv -> {
            Label mid = new Label();
            Label end = new Label();
            prologue(mv, b.name, b.name, null, mid);
            mv.visitFieldInsn(Opcodes.GETSTATIC, b.name, "counter", "I");
            mv.visitJumpInsn(Opcodes.IFNE, end);
            putInt(mv, b.name, "counter", 1);
            mv.visitJumpInsn(Opcodes.GOTO, mid);
            mv.visitLabel(end);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getAd", AD, "Z");
        return b;
    }

    /**
     * The sequence, and a second static method that writes {@code $assertionsDisabled} (never
     * called by the tests).
     *
     * @return the builder
     */
    static Builder assertionWrittenElsewhere() {
        Builder b = new Builder("AssertWrittenElsewhere", Opcodes.V17);
        b.field(AD_FLAGS, AD, "Z", null);
        b.clinit(mv -> {
            prologue(mv, b.name, b.name, null, null);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.staticMethod("flip", "()V", mv -> {
            mv.visitInsn(Opcodes.ICONST_1);
            mv.visitFieldInsn(Opcodes.PUTSTATIC, b.name, AD, "Z");
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getAd", AD, "Z");
        return b;
    }

    /**
     * A static final field without {@code ConstantValue}, never written in {@code <clinit>} (there
     * is none), written by a static method {@code set()}.
     *
     * @param version the class-file version
     * @return the builder
     */
    static Builder finalWrittenOutsideNoConstant(int version) {
        Builder b = new Builder("FinalOutsideNoCv" + version, version);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "O", "Ljava/lang/Object;", null);
        b.staticMethod("set", "()V", mv -> {
            putNewObject(mv, b.name, "O");
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getO", "O", "Ljava/lang/Object;");
        return b;
    }

    /**
     * A {@code static final int K} with {@code ConstantValue 1}, no {@code <clinit>}, written with
     * 9 by a static method {@code set()}.
     *
     * @param version the class-file version
     * @return the builder
     */
    static Builder finalWrittenOutsideWithConstant(int version) {
        Builder b = new Builder("FinalOutsideCv" + version, version);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "K", "I", 1);
        b.staticMethod("set", "()V", mv -> {
            putInt(mv, b.name, "K", 9);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getK", "K", "I");
        return b;
    }

    /**
     * Static finals that nothing writes ({@code Object O}, {@code int I}, no {@code
     * ConstantValue}), and {@code static int counter} assigned 1 in {@code <clinit>}; getters.
     *
     * @param version the class-file version
     * @return the builder
     */
    static Builder neverWritten(int version) {
        Builder b = new Builder("NeverWritten" + (version & 0xFFFF), version);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "O", "Ljava/lang/Object;", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "I", "I", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "counter", "I", null);
        b.clinit(mv -> {
            putInt(mv, b.name, "counter", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getO", "O", "Ljava/lang/Object;");
        b.getter("getI", "I", "I");
        b.getter("getCounter", "counter", "I");
        return b;
    }

    /**
     * A {@code static final ReentrantLock L} and a {@code static final Object O} that nothing
     * writes, a written {@code static int counter}; a getter for each.
     *
     * @return the builder
     */
    static Builder retypedNeverWritten() {
        Builder b = new Builder("RetypedNeverWritten", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "L", "Ljava/util/concurrent/locks/ReentrantLock;", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "O", "Ljava/lang/Object;", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "counter", "I", null);
        b.clinit(mv -> {
            putInt(mv, b.name, "counter", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getL", "L", "Ljava/util/concurrent/locks/ReentrantLock;");
        b.getter("getO", "O", "Ljava/lang/Object;");
        return b;
    }

    /**
     * A pair {@code A}, {@code B extends A}: {@code A} declares {@code static final int x} and writes
     * it through a reference qualified by {@code B} ({@code putstatic B.x:I}).
     *
     * @param tag distinguishes the pair's class names
     * @param version class-file version of both classes
     * @param constantValue {@code x}'s {@code ConstantValue}, or {@code null}
     * @param value the value written
     * @param inClinit whether the write is in {@code A.<clinit>} (else in {@code static void set()})
     * @param hiding whether {@code B} declares its own {@code public static int x} (hiding {@code A.x})
     * @return {@code {A, B}}, unfinished
     */
    static Builder[] subclassQualifiedWrite(
            String tag, int version, Integer constantValue, int value, boolean inClinit, boolean hiding) {
        Builder a = new Builder(PKG + "SubWriteA" + tag, version, "java/lang/Object");
        Builder b = new Builder(PKG + "SubWriteB" + tag, version, a.name);
        a.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "x", "I", constantValue);
        java.util.function.Consumer<MethodVisitor> write = mv -> {
            mv.visitLdcInsn(value);
            mv.visitFieldInsn(Opcodes.PUTSTATIC, b.name, "x", "I");
            mv.visitInsn(Opcodes.RETURN);
        };
        if (inClinit) {
            a.clinit(write);
        } else {
            a.staticMethod("set", "()V", write);
        }
        a.getter("getX", "x", "I");
        a.staticMethod("readViaSub", "()I", mv -> {
            mv.visitFieldInsn(Opcodes.GETSTATIC, b.name, "x", "I");
            mv.visitInsn(Opcodes.IRETURN);
        });
        if (hiding) {
            b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        }
        return new Builder[] {a, b};
    }

    /** Descriptors of the field kinds of {@link #manyFields}, in cycle order. */
    static final String[] MANY_KINDS = {"I", "J", "D", "Z", "Ljava/lang/Object;", "F"};

    /** {@code ConstantValue} of each kind of {@link #manyFields} ({@code null}: none). */
    static final Object[] MANY_VALUES = {100000, 7L, -0.0d, null, null, Float.NaN};

    /**
     * A class with {@code n} public static non-final fields {@code f0 … f(n-1)}, kinds cycling over
     * {@link #MANY_KINDS} with the {@code ConstantValue}s of {@link #MANY_VALUES} (shared constants,
     * so the constant pool grows by one name per field); no {@code <clinit>}.
     *
     * @param simpleName the simple name
     * @param n the number of fields
     * @return the builder
     */
    static Builder manyFields(String simpleName, int n) {
        Builder b = new Builder(simpleName, Opcodes.V17);
        for (int i = 0; i < n; i++) {
            int k = i % MANY_KINDS.length;
            b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "f" + i, MANY_KINDS[k], MANY_VALUES[k]);
        }
        return b;
    }

    /**
     * A {@code static final int K} (no {@code ConstantValue}) written 1 by {@code <clinit>} and 2 by
     * {@code static void set()}; class-file version 61; getter {@code getK}.
     *
     * @return the builder
     */
    static Builder finalWrittenByInitializerAndElsewhere() {
        Builder b = new Builder("FinalBothWrites", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "K", "I", null);
        b.clinit(mv -> {
            putInt(mv, b.name, "K", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.staticMethod("set", "()V", mv -> {
            putInt(mv, b.name, "K", 2);
            mv.visitInsn(Opcodes.RETURN);
        });
        return b;
    }

    /**
     * A pair {@code A}, {@code B extends A}: {@code A} declares a constant {@code static final int K}
     * ({@code ConstantValue 3}) that nothing writes, and reads it as {@code getstatic B.K} and as
     * {@code getstatic A.K}.
     *
     * @return {@code {A, B}}, unfinished
     */
    static Builder[] subclassQualifiedRead() {
        Builder a = new Builder(PKG + "SubReadA", Opcodes.V17, "java/lang/Object");
        Builder b = new Builder(PKG + "SubReadB", Opcodes.V17, a.name);
        a.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "K", "I", 3);
        a.getter("getK", "K", "I");
        a.staticMethod("readViaSub", "()I", mv -> {
            mv.visitFieldInsn(Opcodes.GETSTATIC, b.name, "K", "I");
            mv.visitInsn(Opcodes.IRETURN);
        });
        return new Builder[] {a, b};
    }

    /**
     * A class with two fields whose name and descriptor joined by {@code ':'} coincide: {@code
     * static final LQ; "x:LP"} that nothing writes, and {@code static LP:LQ; "x"} written by {@code
     * set()}; a getter for each. Needs the classes {@code Q} and {@code P:LQ} (unnamed package).
     *
     * @return the builder
     */
    static Builder collidingKeys() {
        Builder c = new Builder("CollidingKeys", Opcodes.V17);
        c.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "x:LP", "LQ;", null);
        c.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "LP:LQ;", null);
        c.staticMethod("set", "()V", mv -> {
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitFieldInsn(Opcodes.PUTSTATIC, c.name, "x", "LP:LQ;");
            mv.visitInsn(Opcodes.RETURN);
        });
        c.getter("getFinal", "x:LP", "LQ;");
        c.getter("getMutable", "x", "LP:LQ;");
        return c;
    }

    /**
     * An empty public class.
     *
     * @param internalName its internal name
     * @return the class file
     */
    static byte[] emptyClass(String internalName) {
        return new Builder(internalName, Opcodes.V17, "java/lang/Object").bytes();
    }

    /**
     * A {@code <clinit>} with two {@code return}s: {@code a = 1; if (a != 0) return; b = 2;
     * return;}.
     *
     * @return the builder
     */
    static Builder multiReturn() {
        Builder b = new Builder("MultiReturn", Opcodes.V17);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "a", "I", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "b", "I", null);
        b.clinit(mv -> {
            Label l = new Label();
            putInt(mv, b.name, "a", 1);
            mv.visitFieldInsn(Opcodes.GETSTATIC, b.name, "a", "I");
            mv.visitJumpInsn(Opcodes.IFEQ, l);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitLabel(l);
            putInt(mv, b.name, "b", 2);
            mv.visitInsn(Opcodes.RETURN);
        });
        return b;
    }

    /**
     * {@code static int x;} assigned 3 in {@code <clinit>}, {@code static final long L} with
     * {@code ConstantValue}, a getter, at a given class-file version.
     *
     * @param version the version
     * @return the builder
     */
    static Builder oldVersion(int version) {
        Builder b = new Builder("OldVersion" + (version & 0xFFFF), version);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "L", "J", 7L);
        b.clinit(mv -> {
            putInt(mv, b.name, "x", 3);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getX", "x", "I");
        return b;
    }

    /**
     * A class with the annotation {@link JmcIgnoreInstrumentation}: a static {@code x} that its
     * initializer sets to 1, a getter of it, and static methods that read, write and make an
     * object of another class.
     *
     * @param other the internal name of the other class, with a static {@code int x}
     * @return the builder
     */
    static Builder ignored(String other) {
        Builder b = new Builder("Ignored", Opcodes.V17);
        b.ignore();
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        b.clinit(mv -> {
            putInt(mv, b.name, "x", 1);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("getX", "x", "I");
        b.staticMethod("readOther", "()I", mv -> {
            mv.visitFieldInsn(Opcodes.GETSTATIC, other, "x", "I");
            mv.visitInsn(Opcodes.IRETURN);
        });
        b.staticMethod("writeOther", "()V", mv -> {
            putInt(mv, other, "x", 5);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.staticMethod("makeOther", "()Ljava/lang/Object;", mv -> {
            mv.visitTypeInsn(Opcodes.NEW, other);
            mv.visitInsn(Opcodes.DUP);
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, other, "<init>", "()V", false);
            mv.visitInsn(Opcodes.ARETURN);
        });
        return b;
    }

    /**
     * A class with the annotation {@link JmcIgnoreInstrumentation}, or an interface, whose static
     * initializer has a store in an array, a handler of its own that is needed, and two
     * returns, of which it takes the second. It leaves {@code x == 1} and {@code y == 2}.
     *
     * @param isInterface whether to build an interface
     * @param version the class-file version
     * @return the builder
     */
    static Builder runsOnce(boolean isInterface, int version) {
        Builder b = initializedOnce("RunsOnce", isInterface, version);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
        b.field(access, "a", "[Ljava/lang/Object;", null);
        b.field(access, "x", "I", null);
        b.field(access, "y", "I", null);
        b.clinit(mv -> {
            Label start = new Label();
            Label end = new Label();
            Label handler = new Label();
            Label after = new Label();
            Label second = new Label();
            mv.visitTryCatchBlock(start, end, handler, "java/lang/NumberFormatException");
            mv.visitInsn(Opcodes.ICONST_1);
            mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/Object");
            mv.visitInsn(Opcodes.DUP);
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitLdcInsn("element");
            mv.visitInsn(Opcodes.AASTORE);
            mv.visitFieldInsn(Opcodes.PUTSTATIC, b.name, "a", "[Ljava/lang/Object;");
            mv.visitLabel(start);
            mv.visitLdcInsn("no number");
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Integer", "parseInt",
                    "(Ljava/lang/String;)I", false);
            mv.visitInsn(Opcodes.POP);
            mv.visitLabel(end);
            mv.visitJumpInsn(Opcodes.GOTO, after);
            mv.visitLabel(handler);
            mv.visitInsn(Opcodes.POP);
            putInt(mv, b.name, "x", 1);
            mv.visitLabel(after);
            mv.visitFieldInsn(Opcodes.GETSTATIC, b.name, "x", "I");
            mv.visitJumpInsn(Opcodes.IFNE, second);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitLabel(second);
            putInt(mv, b.name, "y", 2);
            mv.visitInsn(Opcodes.RETURN);
        });
        return b;
    }

    /** The message of the exception that {@link #throwsOnce} throws. */
    static final String THROWN = "from the initializer";

    /**
     * A class with the annotation {@link JmcIgnoreInstrumentation}, or an interface, whose static
     * initializer has no return and throws an {@code IllegalStateException}.
     *
     * @param isInterface whether to build an interface
     * @param version the class-file version
     * @return the builder
     */
    static Builder throwsOnce(boolean isInterface, int version) {
        Builder b = initializedOnce("ThrowsOnce", isInterface, version);
        b.clinit(mv -> {
            String type = "java/lang/IllegalStateException";
            mv.visitTypeInsn(Opcodes.NEW, type);
            mv.visitInsn(Opcodes.DUP);
            mv.visitLdcInsn(THROWN);
            mv.visitMethodInsn(
                    Opcodes.INVOKESPECIAL, type, "<init>", "(Ljava/lang/String;)V", false);
            mv.visitInsn(Opcodes.ATHROW);
        });
        return b;
    }

    /**
     * Starts an interface, or a class with the annotation {@link JmcIgnoreInstrumentation}: the
     * static initializer of either runs once in the JVM.
     *
     * @param simpleName the beginning of the simple name
     * @param isInterface whether to build an interface
     * @param version the class-file version
     * @return the builder
     */
    private static Builder initializedOnce(String simpleName, boolean isInterface, int version) {
        String unique = simpleName + (version & 0xFFFF);
        if (isInterface) {
            int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT;
            return new Builder(access, "I" + unique, version, "java/lang/Object");
        }
        return new Builder(unique, version).ignore();
    }

    /**
     * An enum without constants whose initializer sets a static {@code x} to 5, with two static
     * getters of it, {@code get$unsynchronized} and {@code $jmc$x}.
     *
     * @return the builder
     */
    static Builder enumWithGeneratedNames() {
        int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER | Opcodes.ACC_ENUM;
        Builder b = new Builder(flags, "EnumWithNames", Opcodes.V17, "java/lang/Enum");
        b.field(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "x", "I", null);
        b.clinit(mv -> {
            putInt(mv, b.name, "x", 5);
            mv.visitInsn(Opcodes.RETURN);
        });
        b.getter("get$unsynchronized", "x", "I");
        b.getter("$jmc$x", "x", "I");
        return b;
    }

    /**
     * A class whose static methods pass their arguments to {@code Class.forName} and to methods
     * of {@code java.lang.reflect.Field}: {@code byName}, {@code byLoader}, {@code get}, {@code
     * getLong}, {@code set}, {@code setInt}, {@code setLong}, {@code setDouble}.
     *
     * @param simpleName the simple name
     * @return the builder
     */
    static Builder reflecting(String simpleName) {
        Builder b = new Builder(simpleName, Opcodes.V17);
        String name = "(Ljava/lang/String;)Ljava/lang/Class;";
        b.staticMethod("byName", name, mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Class", "forName", name, false);
            mv.visitInsn(Opcodes.ARETURN);
        });
        String loader = "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;";
        b.staticMethod("byLoader", loader, mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ILOAD, 1);
            mv.visitVarInsn(Opcodes.ALOAD, 2);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Class", "forName", loader, false);
            mv.visitInsn(Opcodes.ARETURN);
        });
        fieldCall(b, "get", "", "Ljava/lang/Object;");
        fieldCall(b, "getLong", "", "J");
        fieldCall(b, "set", "Ljava/lang/Object;", "V");
        fieldCall(b, "setInt", "I", "V");
        fieldCall(b, "setLong", "J", "V");
        fieldCall(b, "setDouble", "D", "V");
        return b;
    }

    /**
     * Adds a static method that calls the method of {@code Field} with the same name.
     *
     * @param b the builder
     * @param method the name of both methods
     * @param value the descriptor of the value to write, or an empty string for a read
     * @param result the descriptor of the result
     */
    private static void fieldCall(Builder b, String method, String value, String result) {
        String field = "java/lang/reflect/Field";
        String rest = "Ljava/lang/Object;" + value + ")" + result;
        b.staticMethod(method, "(L" + field + ";" + rest, mv -> {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            if (!value.isEmpty()) {
                mv.visitVarInsn(Type.getType(value).getOpcode(Opcodes.ILOAD), 2);
            }
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, field, method, "(" + rest, false);
            mv.visitInsn(Type.getType(result).getOpcode(Opcodes.IRETURN));
        });
    }

    /**
     * A class with public static fields {@code o}, {@code i}, {@code j} and {@code d} of the types
     * {@code Object}, {@code int}, {@code long} and {@code double}, and no initializer.
     *
     * @return the builder
     */
    static Builder holder() {
        Builder b = new Builder("Holder", Opcodes.V17);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
        b.field(access, "o", "Ljava/lang/Object;", null);
        b.field(access, "i", "I", null);
        b.field(access, "j", "J", null);
        b.field(access, "d", "D", null);
        return b;
    }

    /**
     * One field of every descriptor kind, none initialized, no {@code <clinit>}, plus a
     * non-final {@code ConstantValue} of each primitive kind and {@code String}.
     *
     * @return the builder
     */
    static Builder everyDescriptor() {
        Builder b = new Builder("EveryDescriptor", Opcodes.V17);
        int s = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
        String[] descs = {"Z", "B", "C", "S", "I", "J", "F", "D", "Ljava/lang/Object;", "[I"};
        for (String d : descs) {
            b.field(s, "d" + (d.length() == 1 ? d : d.startsWith("[") ? "Arr" : "Obj"), d, null);
        }
        b.field(s, "cvI", "I", Integer.MIN_VALUE);
        b.field(s, "cvJ", "J", Long.MIN_VALUE);
        b.field(s, "cvF", "F", Float.NaN);
        b.field(s, "cvD", "D", -0.0d);
        b.field(s, "cvS", "Ljava/lang/String;", "cv");
        b.field(s, "cvZ", "Z", 1);
        b.field(s, "cvZero", "I", 0);
        return b;
    }
}
