package org.mpi_sws.jmc.agent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.agent.visitors.*;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassReader;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.IllegalClassFormatException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * The {@link ClassFileTransformer} that JMC registers with the JVM during the premain phase.
 *
 * <p>The JVM calls {@link #transform} for every class as it is loaded. This class is the bridge
 * between the agent's configuration and the instrumentation pipeline: it uses a {@link JmcMatcher}
 * (built from {@link AgentArgs}) to decide whether a class is in scope, skips classes annotated with
 * {@code @JmcIgnoreInstrumentation}, and otherwise delegates the actual bytecode rewriting to {@link
 * JmcVisitor#transform}. When debug mode is enabled it also persists each instrumented class to disk.
 */
public class PremainInstrumentor implements ClassFileTransformer {
    /** Logger for instrumentation progress and errors. */
    private static final Logger LOGGER = LogManager.getLogger(PremainInstrumentor.class);

    /** What the log adds if the option {@code scalaLibrary} is false. */
    private static final String SCALA_OFF =
            ". The library is off by default: JMC by default runs static initialisers again at the"
                    + " start of an execution, and then with the library instrumented a correct"
                    + " program can be refused and trust can hang. JMC does not see races in"
                    + " collections, a Promise or a Future of the library if they are not"
                    + " instrumented, so a check can pass although the program has one. To see most"
                    + " of those in the mutable collections, name scala.collection.mutable. in"
                    + " instrumentingPackages next to the packages of the program, which is left"
                    + " out if it is not named; this prefix does not cover Promise and Future. Use"
                    + " random or pct then, since by default trust can hang on a correct program,"
                    + " and executions can be lost. With jmcManagedStatics=on a check is then"
                    + " refused if the program uses collections of the library. A package of the"
                    + " program inside scala is"
                    + " instrumented only if instrumentingPackages has a longer prefix for it, such"
                    + " as scala.concurrent.mytest. To instrument the library, excludedPackages"
                    + " must not name it; use the option scalaLibrary=true";

    /** The parsed agent configuration; supplies the debug flag and save path used by {@link #record}. */
    private final AgentArgs agentArgs;
    /** The scope filter deciding which classes are instrumented (built from {@code agentArgs}). */
    private final JmcMatcher matcher;

    /** The JVM's instrumentation, asked for the loaded classes; null if there is none. */
    private final Instrumentation instrumentation;

    /** Whether a class of the Scala library was seen, and the setting for it was logged. */
    private final AtomicBoolean scalaSeen = new AtomicBoolean();

    /**
     * Constructs a new PremainInstrumentor with the specified agent arguments, which does not know
     * the loaded classes.
     *
     * @param agentArgs the agent arguments containing configuration for instrumentation
     */
    public PremainInstrumentor(AgentArgs agentArgs) {
        this(agentArgs, null);
    }

    /**
     * Constructs a new PremainInstrumentor with the specified agent arguments.
     *
     * @param agentArgs the agent arguments containing configuration for instrumentation
     * @param instrumentation the JVM's instrumentation, or null
     */
    public PremainInstrumentor(AgentArgs agentArgs, Instrumentation instrumentation) {
        this.agentArgs = agentArgs;
        this.instrumentation = instrumentation;
        this.matcher =
                new JmcMatcher(
                        agentArgs.getInstrumentingPackages(),
                        agentArgs.getExcludedPackages(),
                        agentArgs.isScalaLibrary());
    }

    /** How many superclasses outside the packages are followed up to one inside them. */
    private static final int SUPERCLASS_DEPTH = 32;

    /**
     * Records a refusal for a class outside the packages that has static state of its own,
     * a static initializer or a static field without a constant value, and extends a class
     * inside the packages that has such state too, directly or above other classes. The
     * class files of the superclasses are read through the loader; one inside the packages
     * that cannot be read is taken to have static state. The class is loaded as it is. A
     * class of the Java platform, of the test tools or of the agent is not looked at.
     */
    private void refuseIfSubclassWithStatics(
            byte[] classFile, ClassLoader loader, String className) {
        if (JmcMatcher.isNeverChanged(className)) {
            return;
        }
        ClassReader reader;
        try {
            reader = new ClassReader(classFile);
        } catch (RuntimeException e) {
            // A class file that cannot be read is the business of the scan before this one.
            return;
        }
        if ((reader.getAccess() & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ENUM)) != 0
                || !hasStaticState(reader)) {
            return;
        }
        String above = reader.getSuperName();
        for (int depth = 0; above != null && depth < SUPERCLASS_DEPTH; depth++) {
            String dotted = above.replace('/', '.');
            if (JmcMatcher.isNeverChanged(dotted)) {
                return;
            }
            boolean inside = this.matcher.matches(above, loader);
            ClassReader superclass = null;
            if (loader != null) {
                try (InputStream in = loader.getResourceAsStream(above + ".class")) {
                    superclass = in == null ? null : new ClassReader(in);
                } catch (IOException | RuntimeException e) {
                    superclass = null;
                }
            }
            if (inside && (superclass == null || hasStaticState(superclass))) {
                LOGGER.warn(
                        "Class {} is outside the instrumented packages, has static state of"
                                + " its own and extends class {}, which has static state;"
                                + " every check of this JVM will end as not supported",
                        className,
                        dotted);
                JmcRefusal.outsideSubclassHasStatics(className, dotted);
                return;
            }
            if (superclass == null) {
                return;
            }
            above = superclass.getSuperName();
        }
    }

    /** Whether a class declares a static initializer or a static field without a constant. */
    private static boolean hasStaticState(ClassReader reader) {
        boolean[] found = new boolean[1];
        reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public FieldVisitor visitField(
                            int access, String name, String desc, String sig, Object value) {
                        if ((access & Opcodes.ACC_STATIC) != 0
                                && !((access & Opcodes.ACC_FINAL) != 0 && value != null)) {
                            found[0] = true;
                        }
                        return null;
                    }

                    @Override
                    public MethodVisitor visitMethod(
                            int access, String name, String desc, String sig, String[] thrown) {
                        if (name.equals("<clinit>")) {
                            found[0] = true;
                        }
                        return null;
                    }
                },
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found[0];
    }

    /**
     * Transforms the class file buffer of a class being loaded or redefined.
     *
     * <p>The steps are:
     *
     * <ol>
     *   <li>Copy the input buffer (the JVM requires that {@code classFileBuffer} itself is not
     *       mutated).
     *   <li>Take the name from the class file if the loader gave none.
     *   <li>If the class is one of the Scala library, log the setting for it at the first one, and add
     *       the refusals of {@link JmcScalaRefusalVisitor}, also if the user excludes the class.
     *   <li>Ask {@link #matcher} whether the class is in scope; if not, return the copy.
     *   <li>Run {@link JmcIgnoreVisitor} to check for the {@code @JmcIgnoreInstrumentation} annotation;
     *       if present, return the copy, unchanged without managed static initialization and with
     *       the calls of {@link JmcVisitor#staticUseCalls} added with it.
     *   <li>Delegate the actual instrumentation to {@link JmcVisitor#transform}, which applies the full
     *       ordered visitor pipeline (sync pre-scan, enum/finalizer opt-outs, then the chained
     *       type-replacement and inline-instrumentation visitors).
     *   <li>With managed static initialization, record what the class looked like before the
     *       instrumentation ({@link #recordMetadata}), except for an enum or a class with a
     *       finalizer.
     *   <li>If debug mode is enabled, persist the instrumented bytes via {@link #record}.
     * </ol>
     *
     * <p>If any of these steps fails, the JVM loads the class unchanged, whatever is thrown
     * here. The class is therefore reported with {@link JmcRefusal#classNotInstrumented}, which
     * makes every check of this JVM end as not supported, and the failure is logged. A {@link
     * JmcUnsupportedFeatureException} and an {@link Error} are then propagated; any other
     * exception is rethrown as an {@link IllegalClassFormatException} naming the class.
     *
     * @param loader the defining loader of the class to be transformed, may be {@code null} if the
     *     bootstrap loader
     * @param className the name of the class in the internal form of fully qualified class and
     *     interface names as defined in <i>The Java Virtual Machine Specification</i>. For example,
     *     <code>"java/util/List"</code>. It is {@code null} if the loader defined the class
     *     without a name.
     * @param classBeingRedefined if this is triggered by a redefine or retransform, the class being
     *     redefined or retransformed; if this is a class load, {@code null}
     * @param protectionDomain the protection domain of the class being defined or redefined
     * @param classFileBuffer the input byte buffer in class file format - must not be modified
     * @return the transformed class file, or an unchanged copy if the class is out of scope; a
     *     class annotated to be ignored is returned unchanged, or with managed static
     *     initialization with only the calls of {@link JmcVisitor#staticUseCalls}; an enum and a
     *     class with a finalizer get the calls that note accesses to array elements and to
     *     state of enum constants, and with managed static initialization those calls too. In
     *     each case a class of the Scala library has the refusals too
     * @throws IllegalClassFormatException if instrumentation fails for a reason other than an
     *     unsupported feature
     * @throws JmcUnsupportedFeatureException if the class uses a concurrent feature JMC does not
     *     support
     */
    public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classFileBuffer)
            throws IllegalClassFormatException, JmcUnsupportedFeatureException {
        String finalClassName = null;
        try {
            if (this.agentArgs.isManagedStatics()) {
                JmcOutsideUseScan.noteLoad();
            }
            byte[] copiedClassBuffer = Arrays.copyOf(classFileBuffer, classFileBuffer.length);
            // A loader may define a class without giving its name; the class file has it.
            String internalName =
                    className != null
                            ? className
                            : new ClassReader(copiedClassBuffer).getClassName();
            finalClassName = internalName.replace("/", ".");

            if (JmcMatcher.isOfScalaLibrary(finalClassName)) {
                if (scalaSeen.compareAndSet(false, true)) {
                    LOGGER.info(
                            "The program uses the Scala library: scalaLibrary={},"
                                    + " excludedPackages={}, instrumentingPackages={}{}",
                            agentArgs.isScalaLibrary(),
                            agentArgs.getExcludedPackages(),
                            agentArgs.getInstrumentingPackages(),
                            agentArgs.isScalaLibrary() ? "" : SCALA_OFF);
                }
                // Also for an excluded class: its threads would run or wait outside JMC.
                copiedClassBuffer =
                        JmcScalaRefusalVisitor.transform(
                                copiedClassBuffer, name -> this.matcher.matches(name, loader));
            }

            if (!this.matcher.matches(finalClassName, loader)) {
                if (this.agentArgs.isManagedStatics()) {
                    // The class is loaded unchanged; a static field of an instrumented class
                    // that it uses would not be initialized by that use.
                    JmcOutsideUseScan.shownInside(loader, finalClassName);
                    // The question does not keep the loader: the scan can hold it for long.
                    JmcOutsideUseScan.check(
                            copiedClassBuffer,
                            loader,
                            finalClassName,
                            name -> matcher.matches(name, null));
                    refuseIfSubclassWithStatics(copiedClassBuffer, loader, finalClassName);
                }
                return copiedClassBuffer;
            }

            if (this.agentArgs.isManagedStatics()) {
                JmcOutsideUseScan.shownInside(loader, finalClassName);
            }

            ClassReader tempCr = new ClassReader(copiedClassBuffer);
            ClassWriter tempCw =
                    new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);

            JmcIgnoreVisitor ignoreVisitor = new JmcIgnoreVisitor(tempCw);
            tempCr.accept(
                    ignoreVisitor,
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

            if (ignoreVisitor.hasIgnoreAnnotation()) {
                // No instrumentation for a class with the JmcIgnoreInstrumentation annotation,
                // except the calls that initialize the classes it uses.
                return this.agentArgs.isManagedStatics()
                        ? JmcVisitor.staticUseCalls(copiedClassBuffer)
                        : copiedClassBuffer;
            }

            LOGGER.info("Instrumenting class: {}", finalClassName);
            boolean managedStatics = this.agentArgs.isManagedStatics();
            byte[] transformed = JmcVisitor.transform(
                            copiedClassBuffer,
                            agentArgs.getInstrumentationLevel(),
                            agentArgs.isReadValues(),
                            managedStatics,
                            loader,
                            name -> matcher.matches(name, loader),
                            loadedClasses(loader));
            // An enum or a class with a finalizer keeps its members; it has no record.
            boolean onlyCalls = JmcVisitor.lastGotOnlyCalls();
            if (managedStatics && !onlyCalls && transformed != copiedClassBuffer) {
                // As received: the refusals can add methods to a class of the Scala library.
                recordMetadata(loader, finalClassName, classFileBuffer, transformed);
            }
            if (this.agentArgs.isDebug()) {
                record(internalName, transformed);
            }
            return transformed;
        } catch (Throwable e) {
            // The JVM ignores what a transformer throws and loads the class unchanged, so the
            // failure is recorded where the checker finds it.
            // A failure before the name is known cannot be judged out of scope; it is recorded.
            String name = finalClassName != null ? finalClassName : String.valueOf(className);
            // First the record: describing or logging the failure can fail itself.
            JmcRefusal.classNotInstrumented(name);
            String text = describe(e);
            try {
                LOGGER.error(
                        "Class {} could not be instrumented and is loaded unchanged; every check"
                                + " of this JVM will end as not supported (the agent option"
                                + " excludedPackages leaves a class out on purpose): {}",
                        name,
                        text);
            } catch (Throwable ignored) {
                // What is thrown on is the failure of the instrumentation, not of its log line.
            }
            if (e instanceof Error) {
                throw (Error) e;
            } else if (e instanceof JmcUnsupportedFeatureException) {
                throw new JmcUnsupportedFeatureException(text);
            } else {
                throw new IllegalClassFormatException(
                        "Error instrumenting class: " + name + " Error: " + text);
            }
        } finally {
            if (this.agentArgs.isManagedStatics()) {
                // A class that was loaded during this transformation is loaded by now.
                JmcOutsideUseScan.noteLoad();
            }
        }
    }

    /**
     * The text of a failure for a message. A throwable of the program can reach the agent, and
     * its own methods can throw.
     *
     * @param e the failure
     * @return its message for an unsupported feature, else its {@code toString()}; the name of
     *     its class if that throws
     */
    private static String describe(Throwable e) {
        try {
            return e instanceof JmcUnsupportedFeatureException ? e.getMessage() : e.toString();
        } catch (Throwable thrown) {
            return e.getClass().getName();
        }
    }

    /**
     * Records, for the runtime, what an instrumented class looked like before the
     * instrumentation: its members, which fields were {@code final}, which static fields are
     * still {@code final} (read from the returned class file), which members were renamed or
     * retyped, and which of the generated
     * static-initialization methods it declares ({@link JmcClassMetadata}).
     *
     * @param loader the defining loader of the class, possibly {@code null}
     * @param binaryName the binary name of the class
     * @param original the class file as received
     * @param transformed the class file the pipeline returned
     */
    private static void recordMetadata(
            ClassLoader loader, String binaryName, byte[] original, byte[] transformed) {
        List<JmcClassMetadata.Member> originalMembers = members(original);
        Set<String> emitted = new HashSet<>();
        // Read from the returned class file itself, so the record cannot disagree with it (a
        // field that a visitor retyped appears here under its new descriptor).
        Set<String> emittedFinalStatics = new HashSet<>();
        boolean declaresReset = false;
        boolean declaresBody = false;
        for (JmcClassMetadata.Member member : members(transformed)) {
            emitted.add(
                    JmcClassMetadata.changedKey(
                            member.method(), member.name(), member.descriptor()));
            if (!member.method()
                    && (member.access() & Opcodes.ACC_STATIC) != 0
                    && (member.access() & Opcodes.ACC_FINAL) != 0) {
                emittedFinalStatics.add(member.key());
            }
            if (member.method()
                    && member.descriptor().equals(JmcClassMetadata.STATIC_HELPER_DESCRIPTOR)) {
                declaresReset |= member.name().equals(JmcClassMetadata.STATIC_RESET_NAME);
                declaresBody |= member.name().equals(JmcClassMetadata.STATIC_INIT_BODY_NAME);
            }
        }
        Set<String> changed = new HashSet<>();
        for (JmcClassMetadata.Member member : originalMembers) {
            // The static initializer is not a member a program can look up.
            if (member.method() && member.name().equals("<clinit>")) {
                continue;
            }
            String key =
                    JmcClassMetadata.changedKey(
                            member.method(), member.name(), member.descriptor());
            if (!emitted.contains(key)) {
                changed.add(key);
            }
        }
        JmcStaticInitScan scan = JmcStaticInitScan.scan(original);
        JmcClassMetadata.record(
                loader,
                new JmcClassMetadata(
                        binaryName,
                        originalMembers,
                        scan.getOriginalFinalFields(),
                        emittedFinalStatics,
                        changed,
                        declaresReset,
                        declaresBody));
    }

    /**
     * Lists the fields and methods a class file declares, in class-file order.
     *
     * @param classFile the class file
     * @return its fields, then its methods
     */
    private static List<JmcClassMetadata.Member> members(byte[] classFile) {
        List<JmcClassMetadata.Member> fields = new ArrayList<>();
        List<JmcClassMetadata.Member> methods = new ArrayList<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public FieldVisitor visitField(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    Object value) {
                                fields.add(
                                        new JmcClassMetadata.Member(
                                                false, access, name, descriptor));
                                return null;
                            }

                            @Override
                            public MethodVisitor visitMethod(
                                    int access,
                                    String name,
                                    String descriptor,
                                    String signature,
                                    String[] exceptions) {
                                methods.add(
                                        new JmcClassMetadata.Member(
                                                true, access, name, descriptor));
                                return null;
                            }
                        },
                        ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        fields.addAll(methods);
        return fields;
    }

    /**
     * Scans the classes that the JVM loaded before it showed classes to this transformer, under
     * managed static initialization: a class outside the packages that uses a static field of a
     * class inside them is reported, and so is a class inside them, which has no instrumentation.
     * From then on the scan also sees a class that is loaded while another one is transformed.
     *
     * @param loaded the classes loaded so far
     */
    void checkLoadedBefore(Class<?>[] loaded) {
        JmcOutsideUseScan.start(
                name -> matcher.matches(name, null),
                !agentArgs.getInstrumentingPackages().isEmpty());
        for (Class<?> c : loaded) {
            try {
                // A class of these libraries that is inside the packages is still looked at.
                if (c.getClassLoader() == null
                        || (JmcOutsideUseScan.isAgentLibrary(c.getName())
                                && !matcher.matches(c.getName(), null))) {
                    continue;
                }
                JmcOutsideUseScan.checkLoadedBefore(c);
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("Class {} could not be scanned: {}", c.getName(), e.toString());
            }
        }
        if (instrumentation != null) {
            JmcOutsideUseScan.seenBefore(loaded);
            // Read with the refusal of a check, so at the end of every execution.
            JmcRefusal.beforeTheRecordIsRead(
                    () -> JmcOutsideUseScan.checkLoaded(instrumentation::getAllLoadedClasses));
        }
    }

    /**
     * The loaded classes that a loader or one of its parents was asked for, by name. The JVM is
     * asked at the first use, since most transformations need none of them.
     *
     * @param loader the loader, or null for the bootstrap loader
     * @return the loaded class with a given name (with dots), or null; it never loads a class
     */
    private Function<String, Class<?>> loadedClasses(ClassLoader loader) {
        if (instrumentation == null) {
            return name -> null;
        }
        Map<String, Class<?>> known = new HashMap<>();
        boolean[] asked = new boolean[1];
        return name -> {
            if (!asked[0]) {
                asked[0] = true;
                // A class of a parent that the loader was not asked for yet is found at the parent.
                for (ClassLoader l = loader; ; l = l.getParent()) {
                    for (Class<?> c : instrumentation.getInitiatedClasses(l)) {
                        known.putIfAbsent(c.getName(), c);
                    }
                    if (l == null) {
                        break;
                    }
                }
            }
            return known.get(name);
        };
    }

    /**
     * Writes an instrumented class to disk for debugging.
     *
     * <p>Called from {@link #transform} only when debug mode is enabled ({@link AgentArgs#isDebug()}).
     * The bytes are written to {@code <debugSavePath>/<className>.class} (see {@link
     * AgentArgs#getDebugSavePath()}), creating parent directories as needed. I/O failures are logged
     * and swallowed so that a debug-dump problem never aborts the run.
     *
     * @param className the internal (slash-separated) name of the class, used to build the output path
     * @param classFileBuffer the instrumented class bytes to write
     */
    public void record(String className, byte[] classFileBuffer) {
        String outputDir = this.agentArgs.getDebugSavePath();
        File outFile = new File(outputDir + "/" + className + ".class");
        try {
            LOGGER.debug("Recording instrumented class: {}", className);
            outFile.getParentFile().mkdirs();
            Files.write(outFile.toPath(), classFileBuffer);
        } catch (Exception e) {
            LOGGER.error("Error writing to file: {} {}", outFile.getAbsolutePath(), e);
        }
    }
}
