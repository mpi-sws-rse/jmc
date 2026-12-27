package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;

/**
 * Puts a refusal into the methods of the Scala library that give the program the global execution
 * context or a parallel collection. Both run on a pool of the library, whose threads JMC does not
 * control.
 *
 * <p>It is applied whether or not the agent instruments the library, also to a class that the user
 * excludes, and changes nothing else in the classes. The refusals are at the start of
 *
 * <ul>
 *   <li>{@code global} of {@code ExecutionContext} and of {@code ExecutionContext.Implicits};
 *   <li>the constructor of the pool's thread factory, which every way to make the pool calls first;
 *   <li>every method that hands work to the pool, for a pool that was made before the check; the
 *       pool inherits most of them, and gets a method that overrides each;
 *   <li>the initialisers of the traits that every parallel collection, every builder of one and every
 *       {@code TaskSupport} extends;
 *   <li>the methods with which collections and builders made before the check get their {@code
 *       TaskSupport}.
 * </ul>
 *
 * <p>Outside a check nothing is refused.
 *
 * <p>The names are those of Scala 2.13. Scala 2.11 and 2.12 build these classes differently, and there
 * some of the refusals can be missing.
 */
public final class JmcScalaRefusalVisitor extends ClassVisitor {

    private static final String IMPLEMENTATION = "scala/concurrent/impl/ExecutionContextImpl$";

    private static final String POOL = "java/util/concurrent/ForkJoinPool";

    /** The types in which a pool is given its work. */
    private static final Set<Class<?>> WORK =
            Set.of(Runnable.class, Callable.class, ForkJoinTask.class, Collection.class);

    /** The methods that hand work to a pool, as the JDK that runs the program has them. */
    private static final List<Method> SUBMITTING =
            Arrays.stream(ForkJoinPool.class.getMethods())
                    .filter(JmcScalaRefusalVisitor::takesWork)
                    .toList();

    private static final String THREADS =
            "the thread pool of scala.concurrent.ExecutionContext.global";

    private static final String PARALLEL = "parallel collections (.par, scala.collection.parallel)";

    /** What is refused, by the internal name of the class and the name of the method. */
    private static final Map<String, Map<String, String>> REFUSED =
            Map.of(
                    "scala/concurrent/ExecutionContext$",
                            Map.of("global", "scala.concurrent.ExecutionContext.global"),
                    "scala/concurrent/ExecutionContext$Implicits$",
                            Map.of("global", "scala.concurrent.ExecutionContext.Implicits.global"),
                    IMPLEMENTATION + "DefaultThreadFactory", Map.of("<init>", THREADS),
                    "scala/collection/parallel/ParIterableLike",
                            Map.of("$init$", PARALLEL, "tasksupport", PARALLEL),
                    "scala/collection/parallel/Combiner",
                            Map.of("$init$", PARALLEL, "combinerTaskSupport", PARALLEL),
                    "scala/collection/parallel/Tasks", Map.of("$init$", PARALLEL));

    private final Map<String, String> refused;
    private final boolean isPool;
    private final Set<String> declared = new HashSet<>();

    private JmcScalaRefusalVisitor(
            ClassVisitor cv, Map<String, String> refused, boolean isPool) {
        super(Opcodes.ASM9, cv);
        this.refused = refused;
        this.isPool = isPool;
    }

    /**
     * Adds the refusals to a class of the Scala library.
     *
     * @param classFile the class file
     * @return the class file with the refusals, or {@code classFile} itself if the class has none
     */
    public static byte[] transform(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        String name = reader.getClassName();
        Map<String, String> refused = REFUSED.getOrDefault(name, Map.of());
        boolean isPool = name.startsWith(IMPLEMENTATION) && POOL.equals(reader.getSuperName());
        if (refused.isEmpty() && !isPool) {
            return classFile;
        }
        // The added code has no jumps, so the stack frames stay as they are.
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new JmcScalaRefusalVisitor(writer, refused, isPool), 0);
        return writer.toByteArray();
    }

    /** Not for a bridge: it calls the method that is overridden. */
    private static boolean takesWork(Method method) {
        return !method.isBridge()
                && (method.getModifiers() & (Modifier.STATIC | Modifier.FINAL)) == 0
                && Arrays.stream(method.getParameterTypes()).anyMatch(WORK::contains);
    }

    private static boolean isSubmitting(String name, String descriptor) {
        return SUBMITTING.stream()
                .anyMatch(
                        method ->
                                method.getName().equals(name)
                                        && Type.getMethodDescriptor(method).equals(descriptor));
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
        declared.add(name + descriptor);
        String what = isPool && isSubmitting(name, descriptor) ? THREADS : refused.get(name);
        if (what == null) {
            return mv;
        }
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                JmcUnmodelledVisitor.refuse(mv, what);
            }
        };
    }

    @Override
    public void visitEnd() {
        if (isPool) {
            for (Method method : SUBMITTING) {
                String descriptor = Type.getMethodDescriptor(method);
                if (!declared.contains(method.getName() + descriptor)) {
                    overrideRefusing(method.getName(), descriptor);
                }
            }
        }
        super.visitEnd();
    }

    /** Overrides a method of the pool; without a check it does what it did before. */
    private void overrideRefusing(String name, String descriptor) {
        MethodVisitor mv = super.visitMethod(Opcodes.ACC_PUBLIC, name, descriptor, null, null);
        mv.visitCode();
        JmcUnmodelledVisitor.refuse(mv, THREADS);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        JmcUnmodelledVisitor.loadArguments(mv, descriptor, 1);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, POOL, name, descriptor, false);
        JmcUnmodelledVisitor.end(mv, descriptor);
    }
}
