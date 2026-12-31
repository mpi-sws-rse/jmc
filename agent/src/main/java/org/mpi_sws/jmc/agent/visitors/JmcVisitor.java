package org.mpi_sws.jmc.agent.visitors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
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
     *     accesses to array elements ({@link JmcUntrackedArrays}) and to state of enum constants
     *     ({@link JmcEnumState}), and the use of a class with a finalizer ({@link
     *     JmcFinalizerClass}), are noted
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
     *       finalize()}, the main chain is left out: the class gets only the calls of {@link
     *       JmcUntrackedArrays} and {@link JmcEnumState}, one with a finalizer also those of {@link
     *       JmcFinalizerClass}, and, with managed static initialization, those of {@link
     *       #staticUseCalls}.
     *   <li><b>Transformation chain.</b> A single {@link org.objectweb.asm.ClassReader#accept} drives
     *       the bytes through the chained visitors (outermost first): {@link JmcWaitNotifyVisitor} →
     *       {@link JmcStaticMethodVisitor} → {@link JmcSyncMethodVisitor} → the first parts of {@link
     *       JmcLibraryMethodVisitor} and {@link JmcLambdaVisitor} → {@code
     *       JmcScheduledExecutorClassVisitor} → {@code JmcFutureTaskClassVisitor} → {@code
     *       JmcExecutorsClassVisitor} → {@link JmcAtomicVisitor} → {@link JmcReentrantLockVisitor} →
     *       {@code ThreadClassVisitor} → {@code ThreadCallReplacerClassVisitor} → {@link
     *       JmcNativeMethodVisitor} → {@link JmcConcurrentHashMapVisitor} → {@link
     *       JmcCollectionVisitor} → {@link JmcThreadLocalRandomVisitor} → {@link
     *       JmcThreadSubclassVisitor} → the second parts of the two → {@link JmcUnmodelledVisitor} → {@link JmcThreadNameVisitor} →
     *       {@code ReadWriteClassVisitor} → the {@link org.objectweb.asm.ClassWriter} that emits the
     *       result.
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
     *     accesses to array elements ({@link JmcUntrackedArrays}) and to state of enum constants
     *     ({@link JmcEnumState}), and the use of a class with a finalizer ({@link
     *     JmcFinalizerClass}), are noted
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
     *     accesses to array elements ({@link JmcUntrackedArrays}) and to state of enum constants
     *     ({@link JmcEnumState}), and the use of a class with a finalizer ({@link
     *     JmcFinalizerClass}), are noted
     */
    public static byte[] transform(
            byte[] classFileBuffer, InstrumentationLevel level, boolean readValues) {
        return transform(classFileBuffer, level, readValues, false);
    }

    /**
     * Applies the pipeline at {@link InstrumentationLevel#FULL}, with the legacy or the managed
     * handling of static initialization.
     *
     * @param classFileBuffer the input class file as a byte array
     * @param managedStatics whether JMC manages static initialization in this JVM
     * @return the transformed bytes; for an enum or a class with a finalizer see {@link
     *     #transform(byte[], InstrumentationLevel, boolean, boolean, ClassLoader, Predicate, Function)}
     * @see #transform(byte[], InstrumentationLevel, boolean, boolean)
     */
    public static byte[] transform(byte[] classFileBuffer, boolean managedStatics) {
        return transform(classFileBuffer, InstrumentationLevel.FULL, false, managedStatics);
    }

    /**
     * Applies the JMC instrumentation pipeline to a single class, with the legacy or the managed
     * handling of static initialization.
     *
     * <p>With {@code managedStatics == false} this is {@link #transform(byte[],
     * InstrumentationLevel, boolean)}: the chain described there, unchanged.
     *
     * <p>With {@code managedStatics == true} the pipeline differs in these points:
     *
     * <ul>
     *   <li>An enum or a class with a finalizer gets the calls of {@link #staticUseCalls}.
     *   <li>After the early opt-outs, a class that declares a method under a name JMC generates
     *       is refused ({@link JmcStaticInitScan#rejectReservedNames}).
     *   <li>{@link JmcStaticUseVisitor} stands directly after {@link JmcSyncMethodVisitor}. It adds
     *       the calls that initialize a class at its first use in an execution.
     *   <li>{@link JmcStaticMethodVisitor} is not part of the chain. {@link
     *       JmcManagedStaticVisitor} takes its role and is the last transforming visitor, so that
     *       every other visitor sees the original static initializer and none sees the emptied
     *       one.
     *   <li>{@link JmcMemberCountGuard} stands between it and the class writer and refuses a class
     *       with too many fields or methods.
     *   <li>{@code ReadWriteClassVisitor} is told which static fields stay {@code final} in the
     *       emitted class ({@link JmcStaticInitScan}), because the visitor that removes the
     *       modifier runs after it.
     * </ul>
     *
     * <p>The two chains are never mixed: one call builds exactly one of them.
     *
     * @param classFileBuffer the input class file as a byte array
     * @param level the instrumentation level controlling which visitors are applied
     * @param readValues whether field reads take their values from the scheduling strategy
     * @param managedStatics whether JMC manages static initialization in this JVM
     * @return the transformed class file as a byte array; for an enum or a class with a
     *     finalizer see {@link
     *     #transform(byte[], InstrumentationLevel, boolean, boolean, ClassLoader, Predicate, Function)}
     */
    public static byte[] transform(
            byte[] classFileBuffer,
            InstrumentationLevel level,
            boolean readValues,
            boolean managedStatics) {
        return transform(
                classFileBuffer,
                level,
                readValues,
                managedStatics,
                ClassLoader.getSystemClassLoader(),
                name -> false,
                name -> null);
    }

    /**
     * Applies the pipeline of {@link #transform(byte[], InstrumentationLevel, boolean, boolean)} to
     * a class that {@code loader} defines. The stack frames of the result need the common
     * superclasses of types that the class uses. They are taken from the loaded classes and else
     * from class files (see {@link ClassHierarchy}); they are not loaded for it if the agent
     * instruments them.
     *
     * @param classFileBuffer the input class file as a byte array
     * @param level the instrumentation level controlling which visitors are applied
     * @param readValues whether field reads take their values from the scheduling strategy
     * @param managedStatics whether JMC manages static initialization in this JVM
     * @param loader the loader that defines the class, or {@code null} for the bootstrap loader
     * @param inScope whether the agent instruments the class with a given name (with dots); such a
     *     class can get another superclass
     * @param loaded the loaded class with a given name (with dots) that {@code loader} sees, or
     *     {@code null} if there is none; it must not load a class
     * @return the transformed bytes; for an enum or a class with a finalizer those where only the
     *     accesses to array elements ({@link JmcUntrackedArrays}) and to state of enum constants
     *     ({@link JmcEnumState}), and the use of a class with a finalizer ({@link
     *     JmcFinalizerClass}), are noted, with {@code managedStatics} also with the calls of
     *     {@link #staticUseCalls}
     */
    public static byte[] transform(
            byte[] classFileBuffer,
            InstrumentationLevel level,
            boolean readValues,
            boolean managedStatics,
            ClassLoader loader,
            Predicate<String> inScope,
            Function<String, Class<?>> loaded) {
        return transformWithEnumState(
                JmcEnumState.addCalls(classFileBuffer, loader, inScope),
                level,
                readValues,
                managedStatics,
                loader,
                inScope,
                loaded);
    }

    /** The transformation of a class that has the calls of {@link JmcEnumState}. */
    private static byte[] transformWithEnumState(
            byte[] classFileBuffer,
            InstrumentationLevel level,
            boolean readValues,
            boolean managedStatics,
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


        // The table that the compiler adds for a switch on an enum gets no events for its
        // accesses. Its initializer tells when it begins and ends: with managed static
        // initialization as that of an enum does, else as that of every class does.
        if (JmcSwitchTable.is(classFileBuffer)) {
            ONLY_CALLS.set(true);
            return managedStatics
                    ? staticUseCalls(classFileBuffer)
                    : JmcSwitchTable.bracketed(classFileBuffer);
        }

        // Phase 2: early opt-outs. Enums and classes with finalizers do not go through the main
        // chain; with managed static initialization they get the calls of staticUseCalls.
        ClassReader enumCr = new ClassReader(classFileBuffer);
        ClassWriter enumCw = new HierarchyClassWriter(hierarchy);


        JmcIgnoreEnumVisitor enumVisitor = new JmcIgnoreEnumVisitor(enumCw);
        enumCr.accept(enumVisitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);


        if (enumVisitor.isEnum()) {
            ONLY_CALLS.set(true);
            byte[] noted = JmcUntrackedArrays.note(classFileBuffer, level, hierarchy, true);
            return managedStatics ? staticUseCalls(noted) : noted;
        }

        ClassReader finalizerCr = new ClassReader(classFileBuffer);
        ClassWriter finalizerCw = new HierarchyClassWriter(hierarchy);

        JmcIgnoreFinalizerVisitor finalizerVisitor = new JmcIgnoreFinalizerVisitor(finalizerCw);
        finalizerCr.accept(finalizerVisitor, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

        if (finalizerVisitor.hasFinalizer()) {
            ONLY_CALLS.set(true);
            byte[] noted =
                    JmcFinalizerClass.note(
                            JmcUntrackedArrays.note(classFileBuffer, level, hierarchy, false));
            return managedStatics ? staticUseCalls(noted) : noted;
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
                        managedStatics,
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
                        && withoutArrays.add(receivedName(e) + e.getDescriptor())) {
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
     * The name that a method which became too large has for the visitor of array instructions. With
     * managed static initialization the static initializer gets another name after that visitor.
     */
    private static String receivedName(MethodTooLargeException e) {
        return e.getMethodName().equals(JmcClassMetadata.STATIC_INIT_BODY_NAME)
                ? "<clinit>"
                : e.getMethodName();
    }

    /** Whether the last transformation by the calling thread left out the main chain. */
    private static final ThreadLocal<Boolean> ONLY_CALLS = ThreadLocal.withInitial(() -> false);

    /**
     * Tells whether the last transformation by the calling thread was of a class that gets no
     * instrumentation besides the calls that initialize the classes it uses and those for state
     * of enum constants: an enum, a class with a finalizer, or the table that the compiler adds
     * for a {@code switch} on an enum. Clears the answer.
     *
     * @return whether the class got at most those calls
     */
    public static boolean lastGotOnlyCalls() {
        boolean answer = ONLY_CALLS.get();
        ONLY_CALLS.set(false);
        return answer;
    }

    /**
     * For a class that is otherwise returned unchanged, under managed static initialization: adds
     * the calls that initialize the classes it uses, and calls that tell the runtime when its own
     * static initializer begins and ends. Without the former it would read the static fields of
     * another class as an earlier execution left them.
     *
     * @param classFileBuffer the class file
     * @return the class file with the calls
     */
    public static byte[] staticUseCalls(byte[] classFileBuffer) {
        return JmcStaticUseVisitor.addCalls(classFileBuffer);
    }

    /**
     * The main part of the pipeline; without {@code refusesStores} it adds less code, and in the
     * methods {@code withoutArrays} (name and descriptor) as well.
     */
    private static byte[] instrument(
            byte[] classFileBuffer,
            InstrumentationLevel level,
            boolean readValues,
            boolean managedStatics,
            ClassHierarchy hierarchy,
            JmcSyncScanData syncScanData,
            boolean refusesStores,
            Set<String> withoutArrays) {
        ClassReader cr = new ClassReader(classFileBuffer);
        ClassWriter cw = new HierarchyClassWriter(hierarchy);
        if (managedStatics) {
            JmcStaticInitScan.rejectReservedNames(classFileBuffer, hierarchy);
            JmcStaticInitScan staticScan = JmcStaticInitScan.scan(classFileBuffer);
            // The guard sees every member that reaches the writer, including the generated ones.
            ClassVisitor guarded = new JmcMemberCountGuard(cw);
            accept(
                    cr,
                    managedChain(
                            cr,
                            guarded,
                            syncScanData,
                            staticScan,
                            level,
                            readValues,
                            hierarchy,
                            refusesStores,
                            withoutArrays));
            return cw.toByteArray();
        }

        // Build the visitor chain. When SYNC_POINTS_ONLY, skip ReadWriteVisitor
        // so that plain field accesses don't get yield points.
        ClassVisitor innermost;
        if (level == InstrumentationLevel.SYNC_POINTS_ONLY) {
            // Skip JmcReadWriteVisitor — no field read/write instrumentation
            innermost = cw;
        } else {
            innermost = new JmcReadWriteVisitor.ReadWriteClassVisitor(
                            cw,
                            readValues,
                            withoutArrays,
                            hierarchy,
                            new EarlyFinalFields(hierarchy),
                            cr,
                            new WritesBeforeSuper(cr));
        }

        innermost = new JmcThreadNameVisitor(innermost, hierarchy);

        // sees what the visitors before it have not replaced
        innermost =
                new JmcUnmodelledVisitor(
                        innermost, hierarchy, level != InstrumentationLevel.SYNC_POINTS_ONLY);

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
                                new JmcSyncMethodVisitor(replacing, syncScanData),
                                level != InstrumentationLevel.SYNC_POINTS_ONLY));
        if (level != InstrumentationLevel.SYNC_POINTS_ONLY) {
            cv = new JmcLateUseVisitor(cv, cr);
        }
        accept(cr, tellsCreations(readValues, level) ? new JmcCreationVisitor(cv, hierarchy) : cv);
        return cw.toByteArray();
    }

    /**
     * Builds the chain used when JMC manages static initialization (outermost visitor first).
     * It is the other chain without {@link JmcStaticMethodVisitor}, with {@link
     * JmcStaticUseVisitor} directly after {@link JmcSyncMethodVisitor}, and with {@link
     * JmcManagedStaticVisitor} as the last transforming visitor; between it and the class writer
     * stands {@link JmcMemberCountGuard}, which refuses a class with too many fields or methods.
     *
     * @param cr the class
     * @param cw the end of the chain: the class writer behind its member-count guard
     * @param syncScanData the result of the pre-scan for synchronized methods and blocks
     * @param staticScan the result of the pre-pass over the class's static fields
     * @param level the instrumentation level; with {@link InstrumentationLevel#SYNC_POINTS_ONLY}
     *     the read/write visitor is omitted, as in the legacy chain
     * @param readValues whether field reads take their values from the scheduling strategy
     * @param hierarchy the classes that the class uses, for the visitors of lambdas and of
     *     methods of a library
     * @param refusesStores whether the code that refuses stores in arrays is added
     * @param withoutArrays the methods (name and descriptor) whose array instructions stay as they
     *     are
     * @return the outermost visitor of the chain
     */
    private static ClassVisitor managedChain(
            ClassReader cr,
            ClassVisitor cw,
            JmcSyncScanData syncScanData,
            JmcStaticInitScan staticScan,
            InstrumentationLevel level,
            boolean readValues,
            ClassHierarchy hierarchy,
            boolean refusesStores,
            Set<String> withoutArrays) {
        ClassVisitor inner = new JmcManagedStaticVisitor(cw, staticScan);
        if (level != InstrumentationLevel.SYNC_POINTS_ONLY) {
            inner =
                    new JmcReadWriteVisitor.ReadWriteClassVisitor(
                            inner,
                            readValues,
                            staticScan.getEmittedFinalStatics(),
                            withoutArrays,
                            hierarchy,
                            new EarlyFinalFields(hierarchy),
                            cr,
                            new WritesBeforeSuper(cr));
        }
        inner = new JmcThreadNameVisitor(inner, hierarchy);
        // sees what the visitors before it have not replaced
        inner =
                new JmcUnmodelledVisitor(
                        inner, hierarchy, level != InstrumentationLevel.SYNC_POINTS_ONLY);
        JmcLambdaVisitor lambdas = new JmcLambdaVisitor(hierarchy);
        JmcLibraryMethodVisitor library = new JmcLibraryMethodVisitor(hierarchy, refusesStores);
        inner =
                library.before(
                        lambdas.before(
                                replaceLibraryClasses(
                                        new JmcThreadSubclassVisitor(
                                                lambdas.after(library.after(inner)),
                                                hierarchy))));
        // Inside the visitor of synchronized methods: the call then stands before the monitor of
        // a static synchronized method is taken, as the JVM initializes the class before it.
        inner = new JmcStaticUseVisitor(inner);
        ClassVisitor outer = new JmcWaitNotifyVisitor(new JmcSyncMethodVisitor(inner, syncScanData));
        return tellsCreations(readValues, level) ? new JmcCreationVisitor(outer, hierarchy) : outer;
    }

    /** Whether the created objects are told: for a strategy that gives the values of fields. */
    private static boolean tellsCreations(boolean readValues, InstrumentationLevel level) {
        return readValues && level != InstrumentationLevel.SYNC_POINTS_ONLY;
    }

    /**
     * Drives a class through a chain. A {@link JmcUnsupportedFeatureException} is propagated
     * unchanged; any other exception is wrapped in a {@link RuntimeException}.
     *
     * @param cr the reader of the class file
     * @param cv the outermost visitor of the chain
     */
    private static void accept(ClassReader cr, ClassVisitor cv) {
        try{
            cr.accept(cv, 0);
            } catch (Exception e){
            if (e instanceof JmcUnsupportedFeatureException) {
                throw (JmcUnsupportedFeatureException) e;
            } else {
                throw new RuntimeException(e);
            }
        }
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
