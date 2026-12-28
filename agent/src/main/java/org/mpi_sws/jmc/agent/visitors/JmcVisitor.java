package org.mpi_sws.jmc.agent.visitors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodTooLargeException;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Orchestrator of the JMC instrumentation pipeline.
 *
 * <p>{@link org.mpi_sws.jmc.agent.PremainInstrumentor#transform} delegates the actual bytecode rewriting to this class's
 * {@link #transform} method, which drives the class bytes through every JMC visitor in the correct
 * order. It is the single place that defines how the individual visitors are composed.
 *
 * <p>The pipeline has three phases: a pre-scan that gathers information the later passes need, a set
 * of early opt-outs that abort instrumentation for classes JMC must not rewrite, and the main chain
 * of chained {@link org.objectweb.asm.ClassVisitor}s that performs the transformation.
 */
public class JmcVisitor {
    private static final Logger LOGGER = LogManager.getLogger(JmcVisitor.class);


    /**
     * Applies the pipeline using {@link InstrumentationLevel#FULL} instrumentation.
     *
     * @param classFileBuffer the input class file as a byte array
     * @return the transformed bytes, or those of an enum or a class with a finalizer, where only the
     *     accesses to array elements are noted ({@link JmcUntrackedArrays})
     * @see #transform(byte[], InstrumentationLevel)
     */
    public static byte[] transform(byte[] classFileBuffer) {
        return transform(classFileBuffer, InstrumentationLevel.FULL);
    }

    /**
     * Applies the JMC instrumentation pipeline to a single class at the requested level.
     *
     * <p>Phases, in order:
     *
     * <ol>
     *   <li><b>Pre-scan.</b> {@link JmcSyncScanVisitor} records into a {@link JmcSyncScanData} whether
     *       the class has synchronized instance methods, synchronized static methods, and/or
     *       synchronized blocks. {@link JmcSyncMethodVisitor} needs this before it starts rewriting.
     *   <li><b>Early opt-outs.</b> If {@link JmcIgnoreEnumVisitor} reports the class is an {@code enum},
     *       or {@link JmcIgnoreFinalizerVisitor} reports it declares a {@code protected void
     *       finalize()}, the original {@code classFileBuffer} is returned unchanged.
     *   <li><b>Transformation chain.</b> A single {@link org.objectweb.asm.ClassReader#accept} drives
     *       the bytes through the chained visitors (outermost first): {@link JmcWaitNotifyVisitor} →
     *       {@link JmcStaticMethodVisitor} → {@link JmcSyncMethodVisitor} → {@code
     *       JmcScheduledExecutorClassVisitor} → {@code JmcFutureTaskClassVisitor} → {@code
     *       JmcExecutorsClassVisitor} → {@link JmcAtomicVisitor} → {@link JmcReentrantLockVisitor} →
     *       {@code ThreadClassVisitor} → {@code ThreadCallReplacerClassVisitor} → {@link
     *       JmcNativeMethodVisitor} → {@link JmcCollectionVisitor} → {@link
     *       JmcThreadLocalRandomVisitor} → {@link JmcThreadSubclassVisitor} → {@link
     *       JmcUnmodelledVisitor} → {@link JmcThreadNameVisitor} → {@code ReadWriteClassVisitor} → the
     *       {@link org.objectweb.asm.ClassWriter} that emits the result.
     * </ol>
     *
     * <p>With {@link InstrumentationLevel#SYNC_POINTS_ONLY}, the read/write visitor is omitted;
     * plain field accesses do not introduce yield points. The other phases are unchanged.
     *
     * <p>A {@link JmcUnsupportedFeatureException} thrown during the chain is propagated unchanged; any
     * other exception is wrapped in a {@link RuntimeException}.
     *
     * @param classFileBuffer the input class file as a byte array
     * @param level the instrumentation level controlling which visitors are applied
     * @return the transformed bytes, or those of an enum or a class with a finalizer, where only the
     *     accesses to array elements are noted ({@link JmcUntrackedArrays})
     */
    public static byte[] transform(byte[] classFileBuffer, InstrumentationLevel level) {
        return transform(classFileBuffer, level, false);
    }

    /**
     * Applies the pipeline of {@link #transform(byte[], InstrumentationLevel)}. With {@code
     * readValues}, an instrumented field read additionally takes its value from the scheduling
     * strategy when the strategy supplies one (see {@link JmcReadWriteVisitor}); without it the
     * result is that of {@link #transform(byte[], InstrumentationLevel)}. The other classes that the
     * class uses are taken from their class files as they are, not as the agent instruments them.
     *
     * @param classFileBuffer the input class file as a byte array
     * @param level the instrumentation level controlling which visitors are applied
     * @param readValues whether field reads take their values from the scheduling strategy
     * @return the transformed bytes, or those of an enum or a class with a finalizer, where only the
     *     accesses to array elements are noted ({@link JmcUntrackedArrays})
     */
    public static byte[] transform(
            byte[] classFileBuffer, InstrumentationLevel level, boolean readValues) {
        return transform(
                classFileBuffer,
                level,
                readValues,
                ClassLoader.getSystemClassLoader(),
                name -> false,
                name -> null);
    }

    /**
     * Applies the pipeline of {@link #transform(byte[], InstrumentationLevel, boolean)} to a class
     * that {@code loader} defines. The stack frames of the result need the common superclasses of
     * types that the class uses. They are taken from the loaded classes and else from class files
     * (see {@link ClassHierarchy}); they are not loaded for it if the agent instruments them.
     *
     * @param classFileBuffer the input class file as a byte array
     * @param level the instrumentation level controlling which visitors are applied
     * @param readValues whether field reads take their values from the scheduling strategy
     * @param loader the loader that defines the class, or {@code null} for the bootstrap loader
     * @param inScope whether the agent instruments the class with a given name (with dots); such a
     *     class can get another superclass
     * @param loaded the loaded class with a given name (with dots) that {@code loader} sees, or
     *     {@code null} if there is none; it must not load a class
     * @return the transformed bytes, or those of an enum or a class with a finalizer, where only the
     *     accesses to array elements are noted ({@link JmcUntrackedArrays})
     */
    public static byte[] transform(
            byte[] classFileBuffer,
            InstrumentationLevel level,
            boolean readValues,
            ClassLoader loader,
            Predicate<String> inScope,
            Function<String, Class<?>> loaded) {
        ClassHierarchy hierarchy =
                new ClassHierarchy(new ClassReader(classFileBuffer), loader, inScope, loaded);

        // Phase 1: pre-scan for synchronized methods/blocks (consumed by JmcSyncMethodVisitor).
        ClassReader syncCr = new ClassReader(classFileBuffer);
        ClassWriter syncCw = new HierarchyClassWriter(hierarchy);

        JmcSyncScanData syncScanData = new JmcSyncScanData();
        JmcSyncScanVisitor syncScanVisitor = new JmcSyncScanVisitor(syncCw, syncScanData);
        syncCr.accept(syncScanVisitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);


        // Phase 2: early opt-outs. Enums and classes with finalizers are returned unchanged.
        ClassReader enumCr = new ClassReader(classFileBuffer);
        ClassWriter enumCw = new HierarchyClassWriter(hierarchy);


        JmcIgnoreEnumVisitor enumVisitor = new JmcIgnoreEnumVisitor(enumCw);
        enumCr.accept(enumVisitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);


        if (enumVisitor.isEnum()) {
            return JmcUntrackedArrays.note(classFileBuffer, level, hierarchy);
        }

        ClassReader finalizerCr = new ClassReader(classFileBuffer);
        ClassWriter finalizerCw = new HierarchyClassWriter(hierarchy);

        JmcIgnoreFinalizerVisitor finalizerVisitor = new JmcIgnoreFinalizerVisitor(finalizerCw);
        finalizerCr.accept(finalizerVisitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        if (finalizerVisitor.hasFinalizer()) {
            return JmcUntrackedArrays.note(classFileBuffer, level, hierarchy);
        }


        // Phase 3: the main transformation chain (outermost visitor listed first).
        boolean refusesStores = true;
        Set<String> withoutArrays = new HashSet<>();
        while (true) {
            try {
                return instrument(
                        classFileBuffer,
                        level,
                        readValues,
                        hierarchy,
                        syncScanData,
                        refusesStores,
                        withoutArrays);
            } catch (MethodTooLargeException e) {
                if (refusesStores) {
                    refusesStores = false;
                    LOGGER.warn(
                            "The method {}.{} is too large for the checks of stores in arrays",
                            e.getClassName(),
                            e.getMethodName());
                } else if (!readValues
                        && level != InstrumentationLevel.SYNC_POINTS_ONLY
                        && withoutArrays.add(e.getMethodName() + e.getDescriptor())) {
                    LOGGER.warn(
                            "The method {}.{} is too large for the events of array elements",
                            e.getClassName(),
                            e.getMethodName());
                } else {
                    throw e;
                }
            }
        }
    }

    /**
     * The main part of the pipeline; without {@code refusesStores} it adds less code, and in the
     * methods {@code withoutArrays} (name and descriptor) as well.
     */
    private static byte[] instrument(
            byte[] classFileBuffer,
            InstrumentationLevel level,
            boolean readValues,
            ClassHierarchy hierarchy,
            JmcSyncScanData syncScanData,
            boolean refusesStores,
            Set<String> withoutArrays) {
        ClassReader cr = new ClassReader(classFileBuffer);
        ClassWriter cw = new HierarchyClassWriter(hierarchy);

        // Build the visitor chain. When SYNC_POINTS_ONLY, skip ReadWriteVisitor
        // so that plain field accesses don't get yield points.
        ClassVisitor innermost;
        if (level == InstrumentationLevel.SYNC_POINTS_ONLY) {
            // Skip JmcReadWriteVisitor — no field read/write instrumentation
            innermost = cw;
        } else {
            innermost = new JmcReadWriteVisitor.ReadWriteClassVisitor(
                            cw, readValues, withoutArrays, hierarchy);
        }

        innermost = new JmcThreadNameVisitor(innermost, hierarchy);

        // sees what the visitors before it have not replaced
        innermost = new JmcUnmodelledVisitor(innermost, hierarchy);

        JmcLambdaVisitor lambdas = new JmcLambdaVisitor(hierarchy);
        JmcLibraryMethodVisitor library = new JmcLibraryMethodVisitor(hierarchy, refusesStores);
        ClassVisitor replacing =
                library.before(
                        lambdas.before(
                                replaceLibraryClasses(
                                        new JmcThreadSubclassVisitor(
                                                lambdas.after(library.after(innermost)), hierarchy))));

        ClassVisitor cv =
                new JmcWaitNotifyVisitor(
                        new JmcStaticMethodVisitor(
                                new JmcSyncMethodVisitor(replacing, syncScanData)));
        try{
            cr.accept(cv, 0);
            } catch (Exception e){
            if (e instanceof JmcUnsupportedFeatureException) {
                throw (JmcUnsupportedFeatureException) e;
            } else {
                throw new RuntimeException(e);
            }
        }
        return cw.toByteArray();
    }

    /**
     * The part of the chain that replaces classes of the JDK by those of JMC, in front of {@code
     * next}. {@link ClassHierarchy} uses it too, to know which superclass an instrumented class
     * gets; a new visitor that replaces a superclass belongs here.
     *
     * @param next the visitor that receives the result
     * @return the outermost visitor of the part
     */
    static ClassVisitor replaceLibraryClasses(ClassVisitor next) {
        ClassVisitor cv = new JmcThreadLocalRandomVisitor(next);
        cv = new JmcCollectionVisitor(cv);
        cv = new JmcConcurrentHashMapVisitor(cv);
        cv = new JmcNativeMethodVisitor(cv);
        cv = new JmcThreadVisitor.ThreadCallReplacerClassVisitor(cv);
        cv = new JmcThreadVisitor.ThreadClassVisitor(cv);
        cv = new JmcReentrantLockVisitor(cv);
        cv = new JmcAtomicVisitor(cv);
        cv = new JmcFutureVisitor.JmcExecutorsClassVisitor(cv);
        cv = new JmcFutureVisitor.JmcFutureTaskClassVisitor(cv);
        return new JmcScheduledExecutorVisitor.JmcScheduledExecutorClassVisitor(cv);
    }
}
