package org.mpi_sws.jmc.agent.visitors;

import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.agent.JmcMatcher;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Finds, in a class outside the agent's packages, a use of a static field of a class inside them.
 *
 * <p>With managed static initialization the initializer of a class runs at the first use that
 * instrumented code makes of the class in an execution. A class outside the packages is loaded as
 * the compiler wrote it: its field access has no call that runs the initializer, and it can read
 * the field before the initializer has run. The scan reads the field references in the constant
 * pool of such a class and looks each one up as the JVM does, by reading class files; it loads no
 * class and changes none.
 *
 * <p>A reference counts if the field is static and is declared by a class inside the packages
 * whose initializer the agent moves, or by an interface inside them: the field of an interface
 * is never set again, and instrumented code that uses it is refused. It does not count if the
 * declaring class is an enum, a class with a finalizer or a class or interface marked to be
 * ignored (the JVM initializes these), or if the field is final with a constant value. A class
 * file inside the packages that cannot be
 * read counts. One outside them does not, since such a class is often absent on purpose; the
 * lookup then uses the class file that the agent was shown for that class by the loader of the
 * reading class or one of its parents, or is kept and finished when it is shown.
 *
 * <p>Not seen: an access by reflection, by a method or variable handle that is looked up at run
 * time, or by native code; the creation of an object of a class inside the packages whose
 * constructor arguments read what the initializer of that class writes, since the initializer
 * runs at the entry of the constructor, after the arguments; a use of a static field of a class
 * inside the packages that the JVM initializes itself and that extends a class whose
 * initializer the agent moves, which then does not run; a use in a hidden class, or in a
 * class of JMC other than its tests and example programs; a use in a class that the JVM
 * loaded before the agent started, if its loader does not give its class file; a use in a
 * class of the packages {@code
 * org.apache.logging.log4j} and {@code org.objectweb.asm} (and the packages below them) that
 * the agent was not shown: the agent loads these libraries itself, before it starts and during
 * a transformation. Any other class outside the packages that the JVM loads while another class
 * is transformed, and whose class file is not seen, is reported when the records are next read
 * as loaded without being shown to the agent; this refuses a correct program whose own class
 * loader loads helper classes of its own inside a search for a class file. Classes that the
 * JDK generates for reflection and proxies are not reported. A class inside the packages
 * that the JVM loads while another class is transformed, without showing it to the agent, is
 * reported as not instrumented when the records are next read, if the packages were named; if
 * they were not, nothing reports it, and nothing reports one that is hidden, that the
 * bootstrap or platform loader defines, or that is a class of JMC itself. A class that was
 * shown, whose definition failed, and that
 * the same loader then loads unseen counts as shown. A use through a class without a
 * readable class file is not seen either if that class is defined by a loader that is neither
 * the loader of the reading class nor one of its parents, or if it is never shown to the agent.
 *
 * <p>The scan makes a second decision on the same class file. A class outside the packages
 * that extends a class inside them has no call that initializes that superclass: where code
 * that is not instrumented makes the first use of the subclass in an execution, its code can
 * run before the superclass is initialized, or without initializing it. Such a subclass is
 * reported if a superclass inside the packages has a static initializer or a static field
 * without a constant value and is not one that the JVM initializes itself; a superclass inside
 * the packages whose class file cannot be read counts. The subclass is reported when it is
 * scanned, whether or not the program uses it. Not seen: a hidden class that extends a class
 * inside the packages; a subclass that is a class of the Java platform, of the test tools or
 * of the agent; a subclass that the JVM loaded before the agent started, if its loader does
 * not give its class file and no packages were named; a superclass for which the loader of
 * the subclass gives another class file than the one the class is defined from.
 */
public final class JmcOutsideUseScan {

    private static final Logger LOGGER = LogManager.getLogger(JmcOutsideUseScan.class);

    private static final String IGNORE = "Lorg/mpi_sws/jmc/annotations/JmcIgnoreInstrumentation;";

    private static final int FIELDREF = 9;

    /** What the scan needs of a class file. */
    private static final class Info {
        boolean readable;
        boolean jvmInitialized;
        /** An interface; unless it is marked to be ignored, its fields are never set again. */
        boolean isInterface;
        boolean ignored;
        /** Whether the class declares a static initializer. */
        boolean hasInitializer;
        String superName;
        String[] interfaces = new String[0];
        /** Name and descriptor of each static field; the value says whether it counts. */
        final Map<String, Boolean> statics = new HashMap<>();
        final Set<String> instanceFields = new HashSet<>();
    }

    private static final Info UNREADABLE = new Info();

    /** A loader as a key: by identity, without a call of its methods, and not kept alive. */
    private static final class LoaderKey extends WeakReference<ClassLoader> {
        private final int hash;

        LoaderKey(ClassLoader loader) {
            super(loader);
            hash = System.identityHashCode(loader);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            ClassLoader loader = get();
            return other instanceof LoaderKey key && loader != null && key.get() == loader;
        }
    }

    /** The class files read so far, by loader and internal name. */
    private static final Map<LoaderKey, Map<String, Info>> KNOWN = new ConcurrentHashMap<>();

    /**
     * A lookup that stopped at a class outside the packages whose class file could not be read.
     *
     * @param loader the loader of the class that names the field
     * @param reader the name of that class, with dots
     * @param owner the class named at the access, with slashes
     * @param field name, a colon and descriptor of the field
     * @param inScope whether a class, named with dots, is inside the packages
     */
    private record Waiting(
            WeakReference<ClassLoader> loader,
            String reader,
            String owner,
            String field,
            Predicate<String> inScope) {}

    /** The class files of the classes outside the packages that the agent was shown. */
    private static final Map<LoaderKey, Map<String, Info>> SHOWN = new ConcurrentHashMap<>();

    /** The classes that the agent was shown, inside the packages or not, by loader. */
    private static final Map<LoaderKey, Set<String>> SHOWN_INSIDE = new ConcurrentHashMap<>();

    /**
     * The internal names of the classes that were shown and whose members were not read. The
     * loader is not kept, so a class of the same name in another loader counts as well.
     */
    private static final Set<String> MEMBERS_UNREAD = ConcurrentHashMap.newKeySet();

    /** The lookups to finish when the agent is shown a class, by its internal name. */
    private static final Map<String, List<Waiting>> WAITING = new ConcurrentHashMap<>();

    /** Whether a class is inside the packages, once the agent has started with the option. */
    private static volatile Predicate<String> scope;

    /** Whether a class inside the packages that was loaded without the agent is reported. */
    private static volatile boolean reportsInside;

    /** The loaded classes that were compared with the classes shown to the agent. */
    private static final Set<Class<?>> COMPARED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /** Whether the agent was shown a class since the loaded classes were compared last. */
    private static volatile boolean loadedSinceCompared;

    /** Held during a comparison, so that a second reader waits for its records. */
    private static final Object COMPARING = new Object();

    /** The count of loaded classes at the last complete comparison; read under the lock. */
    private static long countAtComparison = -2;

    private JmcOutsideUseScan() {}

    /** Notes that a class is being loaded or has just been loaded. */
    public static void noteLoad() {
        loadedSinceCompared = true;
    }

    /**
     * Takes the classes that were loaded before the agent started as compared.
     *
     * @param loaded these classes
     */
    public static void seenBefore(Class<?>[] loaded) {
        COMPARED.addAll(List.of(loaded));
    }

    /**
     * Compares the classes that the JVM has loaded with the classes that the agent was shown,
     * if a transformation began or ended, or the JVM loaded a class, since the last comparison.
     * A class inside the packages that was never shown has no instrumentation and is reported,
     * if the packages were named. A class outside them that was never shown is scanned here if
     * the application class loader of the JVM defines it and no lookup of a class of another
     * loader has stopped at it, because the scan then runs no code of the program; any other
     * one is reported as loaded without being shown to the agent. The JVM loads a class
     * without showing it while another class is transformed.
     * Nothing is thrown; a comparison that fails is made again at the next call.
     *
     * @param loaded gives the classes that the JVM has loaded
     */
    public static void checkLoaded(Supplier<Class<?>[]> loaded) {
        synchronized (COMPARING) {
            long count = loadedCount();
            if (scope == null || (!loadedSinceCompared && count == countAtComparison)) {
                return;
            }
            loadedSinceCompared = false;
            try {
                for (Class<?> c : loaded.get()) {
                    if (!COMPARED.contains(c)) {
                        compare(c);
                        // Only now: a class at which the comparison fails is compared again.
                        COMPARED.add(c);
                    }
                }
                countAtComparison = count;
            } catch (Throwable e) {
                // Not compared to the end: the next reading of the records tries again.
                loadedSinceCompared = true;
                try {
                    LOGGER.warn("The loaded classes could not be compared: {}", e.toString());
                } catch (Throwable ignored) {
                    // Nothing may leave this method.
                }
            }
        }
    }

    /**
     * The number of classes that the JVM has loaded so far, also those the agent was not shown;
     * -1 if the JVM does not give it. Then only the transformations say that a class was loaded.
     */
    private static long loadedCount() {
        try {
            return ManagementFactory.getClassLoadingMXBean().getTotalLoadedClassCount();
        } catch (Throwable e) {
            return -1;
        }
    }

    /** Whether a lookup that stopped at a class belongs to a reader of another loader. */
    private static boolean waitsForAnotherLoader(String type, ClassLoader loader) {
        List<Waiting> waiting = WAITING.get(type);
        if (waiting != null) {
            for (Waiting lookup : waiting) {
                // A lookup whose loader is gone, or cannot see the class, is not finished.
                ClassLoader reading = lookup.loader().get();
                if (reading != null && reading != loader && isSelfOrParent(loader, reading)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Reports a loaded class that the agent was not shown, unless it is exempt. */
    private static void compare(Class<?> c) {
        ClassLoader loader = c.getClassLoader();
        String name = c.getName();
        // Only names are asked up to here: a loader of the program is not called.
        if (loader == null
                || c.isArray()
                || c.isHidden()
                || isLeftOut(loader, name)
                || isShownInside(c)
                || Proxy.isProxyClass(c)) {
            return;
        }
        if (scope.test(name)) {
            if (reportsInside) {
                JmcRefusal.insideClassLoadedUnseen(name);
            }
            return;
        }
        // The agent loads classes of its own libraries during a transformation, and the JDK
        // generates classes for reflection and proxies; none of them names a field of the
        // program.
        if (isAgentLibrary(name) || name.startsWith("jdk.internal.reflect.")) {
            return;
        }
        if (loader == ClassLoader.getSystemClassLoader()
                && loader.getClass().getName().startsWith("jdk.internal.loader.")) {
            byte[] classFile = null;
            try (InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in != null) {
                    classFile = in.readAllBytes();
                }
            } catch (IOException | RuntimeException e) {
                classFile = null;
            }
            // A lookup of a class of another loader that stopped at this class would be
            // finished by the scan with that loader, which is code of the program.
            if (classFile != null && !waitsForAnotherLoader(name.replace('.', '/'), loader)) {
                check(classFile, loader, name, scope);
                shownInside(loader, name);
                return;
            }
        }
        JmcRefusal.outsideClassLoadedUnseen(name);
    }

    /**
     * Tells the scan which classes are inside the packages, for {@link #check(Class)}.
     *
     * @param inScope whether a class, named with dots, is inside the packages
     * @param namedPackages whether the packages were named to the agent; if not, every class is
     *     inside, also those that the agent and its logging load before it starts, and these
     *     are not reported
     */
    public static void start(Predicate<String> inScope, boolean namedPackages) {
        reportsInside = namedPackages;
        scope = inScope;
    }

    /**
     * Notes that the agent is shown a class, inside the packages or not, whatever it then does
     * with it.
     *
     * @param loader the loader that defines the class
     * @param name the name of the class, with dots
     */
    public static void shownInside(ClassLoader loader, String name) {
        if (loader != null && !isLeftOut(loader, name)) {
            SHOWN_INSIDE
                    .computeIfAbsent(new LoaderKey(loader), l -> ConcurrentHashMap.newKeySet())
                    .add(name);
        }
    }

    /**
     * Scans a class that the JVM has loaded while another class was transformed, with the
     * classes and interfaces above it, and reports a use that counts. A class inside the
     * packages that the agent was never shown has no instrumentation and is reported as not
     * instrumented, if the packages were named. A class whose loader does not give its class
     * file is not scanned. Does nothing before {@link #start}.
     *
     * @param loaded the class
     */
    public static void check(Class<?> loaded) {
        if (scope == null) {
            return;
        }
        checkOne(loaded, reportsInside && !isShownInside(loaded));
        if (loaded.getSuperclass() != null) {
            check(loaded.getSuperclass());
        }
        for (Class<?> implemented : loaded.getInterfaces()) {
            check(implemented);
        }
    }

    /**
     * Scans a class that the JVM loaded before the agent started, and reports a use that counts.
     * A class inside the packages is reported as not instrumented, if the packages were named.
     * A class whose loader does not give its class file is not scanned.
     *
     * @param loaded the class
     */
    public static void checkLoadedBefore(Class<?> loaded) {
        checkOne(loaded, reportsInside && !isShownInside(loaded));
    }

    private static boolean isShownInside(Class<?> loaded) {
        Set<String> shown = SHOWN_INSIDE.get(new LoaderKey(loaded.getClassLoader()));
        return shown != null && shown.contains(loaded.getName());
    }

    private static void checkOne(Class<?> loaded, boolean reportInside) {
        Predicate<String> inScope = scope;
        ClassLoader loader = loaded.getClassLoader();
        String name = loaded.getName();
        if (inScope == null
                || loaded.isArray()
                || loaded.isPrimitive()
                || loaded.isHidden()
                || isLeftOut(loader, name)) {
            return;
        }
        if (inScope.test(name)) {
            if (reportInside) {
                JmcRefusal.insideClassLoadedUnseen(name);
            }
            return;
        }
        byte[] classFile;
        try (InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                return;
            }
            classFile = in.readAllBytes();
        } catch (Throwable e) {
            // The loader is code of the program; whatever it throws, there is no class file.
            return;
        }
        shownInside(loader, name);
        check(classFile, loader, name, inScope);
    }

    /**
     * Scans the class file of a class outside the packages and reports a use that counts. A class
     * file that cannot be read is reported as well: a use cannot be excluded.
     *
     * @param classFile the class file
     * @param loader the loader that defines the class
     * @param name the name of the class, with dots
     * @param inScope whether a class, named with dots, is inside the packages
     */
    public static void check(
            byte[] classFile, ClassLoader loader, String name, Predicate<String> inScope) {
        if (isLeftOut(loader, name)) {
            return;
        }
        try {
            // Kept for a class that names this one and cannot read its class file from a loader.
            Info info = new Info();
            new ClassReader(classFile)
                    .accept(collector(info), ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
            info.readable = true;
            String type = name.replace('.', '/');
            SHOWN.computeIfAbsent(new LoaderKey(loader), l -> new ConcurrentHashMap<>())
                    .put(type, info);
            finishWaiting(type, loader);
        } catch (RuntimeException e) {
            // Its members cannot be read; the field references below need only the constants.
            LOGGER.debug("The members of class {} could not be read", name);
            MEMBERS_UNREAD.add(name.replace('.', '/'));
            List<Waiting> waiting = WAITING.get(name.replace('.', '/'));
            if (waiting != null && !waiting.isEmpty()) {
                // A lookup stopped at this class and cannot be finished without its members.
                JmcRefusal.outsideClassUsesStatic(name, null);
            }
        }
        checkSuperclasses(classFile, loader, name, inScope);
        String field;
        try {
            field = find(classFile, loader, inScope, name);
        } catch (RuntimeException e) {
            // For example a class file of a version that cannot be read here.
            JmcRefusal.outsideClassUsesStatic(name, null);
            return;
        }
        if (field != null) {
            record(name, field, loader);
        }
    }

    /** How many superclasses of a class outside the packages are looked at. */
    private static final int SUPERCLASS_DEPTH = 255;

    /**
     * Records a refusal for a class outside the packages that extends, directly or above other
     * classes, a class inside the packages with static state: a static initializer or a static
     * field without a constant value. A superclass inside the packages that the JVM
     * initializes itself does not count, and the classes above it are looked at. One whose
     * class file cannot be read counts, and so does a chain that is longer than the limit.
     * The walk ends at a superclass outside the packages without a class file: that class is
     * scanned when it is loaded. A class of the Java platform, of the test tools or of the
     * agent is not looked at, nor an interface or an enum.
     */
    private static void checkSuperclasses(
            byte[] classFile, ClassLoader loader, String className, Predicate<String> inScope) {
        if (JmcMatcher.isNeverChanged(className)) {
            return;
        }
        String above;
        try {
            ClassReader reader = new ClassReader(classFile);
            if ((reader.getAccess() & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ENUM)) != 0) {
                return;
            }
            above = reader.getSuperName();
        } catch (RuntimeException e) {
            // A class file that cannot be read is reported by the scan for field uses.
            return;
        }
        for (int depth = 0; above != null; depth++) {
            String dotted = above.replace('/', '.');
            if (JmcMatcher.isNeverChanged(dotted)) {
                return;
            }
            boolean inside = inScope.test(dotted);
            Info info = depth < SUPERCLASS_DEPTH ? info(above, loader) : UNREADABLE;
            if (!info.readable) {
                if (inside || depth >= SUPERCLASS_DEPTH) {
                    JmcRefusal.outsideSubclassOfUnread(className, dotted);
                    LOGGER.warn(
                            "Class {} is outside the instrumented packages and extends class"
                                    + " {}, whose class file could not be read",
                            className,
                            dotted);
                }
                return;
            }
            if (inside
                    && !info.jvmInitialized
                    && (info.hasInitializer || info.statics.containsValue(true))) {
                JmcRefusal.outsideSubclassOfStatics(className, dotted);
                LOGGER.warn(
                        "Class {} is outside the instrumented packages and extends class {},"
                                + " which has static state",
                        className,
                        dotted);
                return;
            }
            above = info.superName;
        }
    }

    /** Records the use of a field, given as the name of its class, a dot and its name. */
    private static void record(String reader, String field, ClassLoader loader) {
        String declaring = field.substring(0, field.lastIndexOf('.')).replace('.', '/');
        if (info(declaring, loader).isInterface) {
            JmcRefusal.outsideClassUsesInterfaceField(reader, field);
        } else {
            JmcRefusal.outsideClassUsesStatic(reader, field);
        }
    }

    /**
     * Whether a class belongs to a library that the agent itself has loaded before it starts:
     * a class of the packages {@code org.apache.logging.log4j} or {@code org.objectweb.asm} or
     * of a package below one of them. Such a class is not scanned among the classes loaded
     * before the agent starts. A class of another package is, also one whose package name only
     * begins with the same letters.
     *
     * @param name the name of the class, with dots
     * @return {@code true} for a class of these libraries
     */
    public static boolean isAgentLibrary(String name) {
        return name.startsWith("org.apache.logging.log4j.")
                || name.startsWith("org.objectweb.asm.");
    }

    /**
     * Whether a class is never scanned: a class of the JDK, which cannot name a class of the
     * program, one of JMC itself other than its tests and example programs, or one of the few of
     * the Scala library that JMC never instruments (see {@link JmcMatcher#isLeftAsItIs}).
     *
     * @param loader the loader that defines the class
     * @param name the name of the class, with dots
     * @return {@code true} if the class is left out
     */
    public static boolean isLeftOut(ClassLoader loader, String name) {
        if (loader == null || loader == ClassLoader.getPlatformClassLoader()) {
            return true;
        }
        if (JmcMatcher.isLeftAsItIs(name)) {
            return true;
        }
        return name.startsWith("org.mpi_sws.jmc.")
                && !name.startsWith("org.mpi_sws.jmc.test.")
                && !name.startsWith("org.mpi_sws.jmc.programs.");
    }

    /**
     * Looks for a use that counts.
     *
     * @param classFile the class file of a class outside the packages
     * @param loader the loader that defines the class; class files are read from it
     * @param inScope whether a class, named with dots, is inside the packages
     * @return the field, as the name of its class with dots, a dot and its name, or {@code null}
     */
    public static String find(byte[] classFile, ClassLoader loader, Predicate<String> inScope) {
        return find(classFile, loader, inScope, null);
    }

    /**
     * Finishes the lookups that stopped at a class, with the class file that the agent is shown
     * here; a use that counts is reported for the class that names the field. A lookup waits on
     * if the class is not one that the loader of its reader can see through its parents.
     */
    private static void finishWaiting(String type, ClassLoader defining) {
        List<Waiting> waiting = WAITING.get(type);
        if (waiting == null) {
            return;
        }
        for (Waiting lookup : waiting) {
            ClassLoader loader = lookup.loader().get();
            if (loader == null) {
                waiting.remove(lookup);
                continue;
            }
            if (!isSelfOrParent(defining, loader) || !waiting.remove(lookup)) {
                continue;
            }
            List<String> missing = new ArrayList<>();
            String declaring =
                    lookUp(lookup.owner(), lookup.field(), loader, lookup.inScope(), 0, missing);
            if (declaring != null && !declaring.isEmpty()) {
                String name = lookup.field().substring(0, lookup.field().indexOf(':'));
                record(lookup.reader(), declaring.replace('/', '.') + '.' + name, loader);
            } else if (declaring == null) {
                waitFor(missing, lookup, loader);
            }
        }
    }

    /**
     * Keeps a lookup until one of the classes it stopped at is shown. If another thread has
     * shown one in the meantime, the lookup is finished here.
     */
    private static void waitFor(List<String> missing, Waiting lookup, ClassLoader loader) {
        for (String absent : missing) {
            WAITING.computeIfAbsent(absent, t -> new CopyOnWriteArrayList<>()).add(lookup);
        }
        for (String absent : missing) {
            if (MEMBERS_UNREAD.contains(absent)) {
                // The lookup stopped at a class that was shown and whose members were not read.
                JmcRefusal.outsideClassUsesStatic(absent.replace('/', '.'), null);
            }
            for (ClassLoader l = loader; l != null; l = l.getParent()) {
                Map<String, Info> shown = SHOWN.get(new LoaderKey(l));
                if (shown != null && shown.containsKey(absent)) {
                    finishWaiting(absent, l);
                    break;
                }
            }
        }
    }

    private static boolean isSelfOrParent(ClassLoader candidate, ClassLoader loader) {
        for (ClassLoader l = loader; l != null; l = l.getParent()) {
            if (l == candidate) {
                return true;
            }
        }
        return false;
    }

    /** The class file that the agent was shown for a class which the loader or a parent defines. */
    private static Info shownTo(String type, ClassLoader loader) {
        for (ClassLoader l = loader; l != null; l = l.getParent()) {
            Map<String, Info> shown = SHOWN.get(new LoaderKey(l));
            Info info = shown == null ? null : shown.get(type);
            if (info != null) {
                return info;
            }
        }
        return null;
    }

    private static String find(
            byte[] classFile, ClassLoader loader, Predicate<String> inScope, String readerName) {
        ClassReader reader = new ClassReader(classFile);
        char[] buffer = new char[reader.getMaxStringLength()];
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset == 0 || reader.readByte(offset - 1) != FIELDREF) {
                continue;
            }
            String owner = reader.readClass(offset, buffer);
            int nameAndType = reader.getItem(reader.readUnsignedShort(offset + 2));
            String name = reader.readUTF8(nameAndType, buffer);
            String descriptor = reader.readUTF8(nameAndType + 2, buffer);
            if (owner.startsWith("[") || !seen.add(owner + '.' + name + ':' + descriptor)) {
                continue;
            }
            List<String> missing = new ArrayList<>();
            String field = name + ':' + descriptor;
            String declaring = lookUp(owner, field, loader, inScope, 0, missing);
            if (declaring != null && !declaring.isEmpty()) {
                return declaring.replace('/', '.') + '.' + name;
            }
            if (declaring == null && readerName != null) {
                Waiting lookup =
                        new Waiting(new WeakReference<>(loader), readerName, owner, field, inScope);
                waitFor(missing, lookup, loader);
            }
        }
        return null;
    }

    /**
     * The lookup of a field as the JVM does it: the class, then its interfaces, then its
     * superclass.
     *
     * @param missing receives the classes outside the packages at which the lookup stopped
     *     because their class files could not be read
     * @return the class whose field counts, with slashes; the empty text if the field was found
     *     and does not count; {@code null} if it was not found
     */
    private static String lookUp(
            String type,
            String field,
            ClassLoader loader,
            Predicate<String> inScope,
            int depth,
            List<String> missing) {
        if (type == null || isPlatformName(type)) {
            return null;
        }
        if (depth > 255) {
            // The lookup stops here; nothing is excluded, so the use counts.
            return type;
        }
        boolean inside = inScope.test(type.replace('/', '.'));
        Info info = info(type, loader);
        if (!info.readable) {
            if (inside) {
                return type;
            }
            missing.add(type);
            return null;
        }
        Boolean counts = info.statics.get(field);
        if (counts != null) {
            boolean keptInterface = info.isInterface && !info.ignored;
            return inside && counts && (!info.jvmInitialized || keptInterface) ? type : "";
        }
        if (info.instanceFields.contains(field)) {
            return "";
        }
        for (String implemented : info.interfaces) {
            String found = lookUp(implemented, field, loader, inScope, depth + 1, missing);
            if (found != null) {
                return found;
            }
        }
        return lookUp(info.superName, field, loader, inScope, depth + 1, missing);
    }

    private static boolean isPlatformName(String type) {
        return type.startsWith("java/")
                || type.startsWith("javax/")
                || type.startsWith("jdk/")
                || type.startsWith("sun/")
                || type.startsWith("com/sun/");
    }

    private static Map<String, Info> known(ClassLoader loader) {
        LoaderKey key = new LoaderKey(loader);
        Map<String, Info> known = KNOWN.get(key);
        if (known != null) {
            return known;
        }
        // A new loader: the time to forget the loaders that are gone.
        KNOWN.keySet().removeIf(k -> k.get() == null);
        SHOWN.keySet().removeIf(k -> k.get() == null);
        SHOWN_INSIDE.keySet().removeIf(k -> k.get() == null);
        WAITING.values().forEach(list -> list.removeIf(lookup -> lookup.loader().get() == null));
        return KNOWN.computeIfAbsent(key, l -> new ConcurrentHashMap<>());
    }

    private static Info info(String type, ClassLoader loader) {
        Map<String, Info> known = known(loader);
        Info info = known.get(type);
        if (info == null) {
            info = read(type, loader);
            known.put(type, info);
        }
        if (!info.readable) {
            // The class may have been defined from bytes that no loader gives as a resource.
            Info shown = shownTo(type, loader);
            if (shown != null) {
                return shown;
            }
        }
        return info;
    }

    private static Info read(String type, ClassLoader loader) {
        byte[] bytes;
        try (InputStream in = loader.getResourceAsStream(type + ".class")) {
            if (in == null) {
                return UNREADABLE;
            }
            bytes = in.readAllBytes();
        } catch (Throwable e) {
            // The loader is code of the program; whatever it throws, there is no class file.
            return UNREADABLE;
        }
        Info info = new Info();
        try {
            new ClassReader(bytes)
                    .accept(collector(info), ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
        } catch (RuntimeException e) {
            return UNREADABLE;
        }
        info.readable = true;
        return info;
    }

    private static ClassVisitor collector(Info info) {
        return new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(
                    int version,
                    int access,
                    String name,
                    String signature,
                    String superName,
                    String[] interfaces) {
                info.superName = superName;
                info.interfaces = interfaces == null ? new String[0] : interfaces;
                info.jvmInitialized |=
                        (access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ENUM)) != 0;
                info.isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
            }

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                info.jvmInitialized |= IGNORE.equals(descriptor);
                info.ignored |= IGNORE.equals(descriptor);
                return null;
            }

            @Override
            public FieldVisitor visitField(
                    int access, String name, String descriptor, String signature, Object value) {
                String key = name + ':' + descriptor;
                if ((access & Opcodes.ACC_STATIC) == 0) {
                    info.instanceFields.add(key);
                } else {
                    boolean constant = (access & Opcodes.ACC_FINAL) != 0 && value != null;
                    info.statics.put(key, !constant);
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(
                    int access,
                    String name,
                    String descriptor,
                    String signature,
                    String[] exceptions) {
                info.hasInitializer |= name.equals("<clinit>");
                info.jvmInitialized |=
                        name.equals("finalize")
                                && descriptor.equals("()V")
                                && (access & Opcodes.ACC_PROTECTED) != 0;
                return null;
            }
        };
    }
}
