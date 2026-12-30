package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The superclasses and interfaces of the classes that the class being transformed refers to: of a
 * class that is loaded, those of the loaded class; else those in its class file. A class that the
 * agent instruments is not loaded here.
 *
 * <p>Loading such a class here would be wrong in two ways. The class being transformed itself, if it
 * is being defined, would be defined twice, which the JVM refuses. And the JVM does not call an
 * agent for a class that is loaded during a transformation on the same thread: that class would stay
 * uninstrumented, without a message, and the checker would miss the accesses in it. A class outside
 * the agent's scope is loaded if its class file cannot be read.
 *
 * <p>The hierarchy is the one after instrumentation. A loaded class shows it. For a class file of
 * the agent's scope, the superclass is the one that the visitors put in its place, such as {@code
 * JmcThread} for {@code Thread}.
 *
 * <p>Limits, all for class loaders of the program's own. Classes are told apart by name only, so two
 * classes with one name in the hierarchy of one class are taken for one. A loader is trusted to find
 * the class file of the class that it would load, and not to load instrumented classes while it
 * looks for a file.
 *
 * <p>One object serves one transformation and is not safe for use by several threads.
 */
final class ClassHierarchy {

    private static final String OBJECT = "java/lang/Object";

    private static final String FORK_JOIN_THREAD = "java/util/concurrent/ForkJoinWorkerThread";

    /** What is known of a class; {@code superName} is null for Object and for an unknown class. */
    private record Header(boolean isInterface, String superName, String[] interfaces) {}

    private static final Header UNKNOWN = new Header(false, null, new String[0]);

    /** The loader that defines the class being transformed; null for the bootstrap loader. */
    private final ClassLoader loader;

    /** Whether the agent instruments the class with a given name (with dots), by its name. */
    private final Predicate<String> inScope;

    /** The loaded class with a given name (with dots) that the loader sees, or null. */
    private final Function<String, Class<?>> loaded;

    private final Map<String, Header> headers = new HashMap<>();

    private final Map<String, Set<String>> methods = new HashMap<>();

    /**
     * The methods in the class files that the system class loader finds, for all transformations: the many
     * classes of a library share their supertypes. The file of a class is assumed not to change while the JVM runs,
     * whatever is loaded; one that is missing can still come, so it is not recorded. A loader of the program's own is not
     * trusted to give the same file again, and has no entries here.
     */
    private static final Map<String, Set<String>> METHODS_OF_THE_SYSTEM = new ConcurrentHashMap<>();

    /** The class files read so far; empty for a class of which none can be read. */
    private final Map<String, Optional<ClassReader>> readers = new HashMap<>();

    /** Whether the agent instruments a class of its scope; it is asked for every call in a method. */
    private final Map<String, Boolean> instrumented = new HashMap<>();

    /** The class being transformed. */
    private final ClassReader transformed;

    /**
     * Creates the hierarchy for one transformation.
     *
     * @param transformed the class being transformed; its header is taken from here
     * @param loader the loader that defines it, or null for the bootstrap loader
     * @param inScope whether the agent instruments the class with a given name (with dots)
     * @param loaded the loaded class with a given name (with dots) that {@code loader} sees, or null
     *     if there is none; it must not load a class
     */
    ClassHierarchy(
            ClassReader transformed,
            ClassLoader loader,
            Predicate<String> inScope,
            Function<String, Class<?>> loaded) {
        this.transformed = transformed;
        this.loader = loader;
        this.inScope = inScope;
        this.loaded = loaded;
        headers.put(transformed.getClassName(), header(transformed, true));
    }

    /**
     * The common superclass as {@link org.objectweb.asm.ClassWriter#getCommonSuperClass} defines it:
     * the one of the two types that the other can be assigned to, Object if one of them is an
     * interface, else the closest common superclass. A class of which nothing can be found out
     * counts as a direct subclass of Object; the JVM then refuses the transformed class if it needs
     * more.
     *
     * @param type1 the internal name of a class
     * @param type2 the internal name of another class
     * @return the internal name of their common superclass
     */
    String commonSuperClass(String type1, String type2) {
        if (isAssignable(type1, type2)) {
            return type1;
        }
        if (isAssignable(type2, type1)) {
            return type2;
        }
        if (header(type1).isInterface || header(type2).isInterface) {
            return OBJECT;
        }
        Set<String> seen = new HashSet<>();
        for (String t = header(type1).superName; t != null && seen.add(t); t = header(t).superName) {
            if (isAssignable(t, type2)) {
                return t;
            }
        }
        return OBJECT;
    }

    /** Whether a value of the type {@code from} can be assigned to the type {@code to}. */
    private boolean isAssignable(String to, String from) {
        if (to.equals(OBJECT)) {
            return true;
        }
        Set<String> seen = new HashSet<>();
        Deque<String> open = new ArrayDeque<>();
        open.add(from);
        while (!open.isEmpty()) {
            String t = open.remove();
            if (t.equals(to)) {
                return true;
            }
            if (seen.add(t)) {
                Header h = header(t);
                if (h.superName != null) {
                    open.add(h.superName);
                }
                open.addAll(Arrays.asList(h.interfaces));
            }
        }
        return false;
    }

    /**
     * Whether the agent rewrites the types in a method of an interface: whether it instruments the
     * interface that declares the method, which can be one that {@code type} extends. If no class file
     * shows the method, {@code type} is taken for its interface.
     *
     * @param type the internal name of an interface
     * @param name the name of the method
     * @param descriptor its descriptor before instrumentation
     * @return whether the method has other types after instrumentation, if it names replaced ones
     */
    boolean isRewritten(String type, String name, String descriptor) {
        String declaring = declaring(type, name, descriptor);
        return isInstrumented(declaring == null ? type : declaring);
    }

    /**
     * Whether a method belongs to a class or interface that the agent does not instrument, so that it
     * keeps its types.
     *
     * @param type the internal name of the class or interface of which it is called; the method can be
     *     inherited
     * @param name the name of the method
     * @param descriptor its descriptor before instrumentation
     * @return whether a class file outside the agent's scope declares it, and none in the scope before
     */
    boolean isOfLibrary(String type, String name, String descriptor) {
        String declaring = declaring(type, name, descriptor);
        return declaring != null && !isInstrumented(declaring);
    }

    /**
     * Whether a class or interface that {@code type} extends or implements declares a method, and
     * keeps its types.
     *
     * @param type the internal name of a class or interface; its own methods do not count
     * @param name the name of the method
     * @param descriptor its descriptor before instrumentation
     * @return whether the method of {@code type} implements or overrides one with other types
     */
    boolean implementsLibrary(String type, String name, String descriptor) {
        Set<String> seen = new HashSet<>();
        Deque<String> open = new ArrayDeque<>(parents(type));
        while (!open.isEmpty()) {
            String t = open.remove();
            if (seen.add(t)) {
                if (declares(t, name, descriptor) && !isInstrumented(t)) {
                    return true;
                }
                open.addAll(parents(t));
            }
        }
        return false;
    }

    /**
     * Whether a call runs code of the JDK that JMC does not control, because of the superclasses of the
     * class that it names. That is so for every method of a class outside the agent's scope that extends
     * {@code Thread} or a class of {@code java.util.concurrent}: also a method that it declares itself can
     * use what it inherits. Of an instrumented class whose superclass JMC does not replace, it is so for
     * the methods that it inherits; if the superclass is a thread pool, for all methods. An instrumented
     * class whose superclass is a replacement has no such method here, and neither has a class that
     * extends a harmless one, such as an exception.
     *
     * @param type the internal name of the class that the call names
     * @param name the name of the method
     * @param descriptor its descriptor
     * @return whether the call has to be refused; false for the constructor of an instrumented class,
     *     which calls the one of the superclass, where the refusal is
     */
    boolean isUncontrolled(String type, String name, String descriptor) {
        if (type.startsWith("[") || isJmcOrJdk(type)) {
            return false;
        }
        Set<String> seen = new HashSet<>();
        String below = type;
        String up = header(type).superName;
        while (up != null && !isJmcOrJdk(up) && seen.add(up)) {
            below = up;
            up = header(up).superName;
        }
        if (up == null || !ModelledClasses.isUncontrolled(up)) {
            return false;
        }
        if (name.equals("<init>")) {
            return !isInstrumented(type);
        }
        if (ModelledClasses.canBeOfTheJdk(up) || !isInstrumented(below)) {
            return true;
        }
        // the JVM looks in all superclasses before it looks in an interface
        String declaring = type;
        while (declaring != null && !declares(declaring, name, descriptor)) {
            declaring = header(declaring).superName;
        }
        if (declaring == null) {
            declaring = declaring(type, name, descriptor);
        }
        return declaring != null && isJmcOrJdk(declaring);
    }

    /**
     * Finds the vector whose protected field an instruction names, if a class inherits the field and
     * does not hide it.
     *
     * @param type the internal name of the class that the instruction names
     * @param name the name of the field
     * @return the internal name of {@code java.util.Vector} or {@code java.util.Stack}, or of the
     *     replacement, whichever the class extends; null if the field is another one
     */
    String vectorOfField(String type, String name) {
        switch (name) {
            case "elementData", "elementCount", "capacityIncrement", "modCount" -> {}
            default -> {
                return null;
            }
        }
        Set<String> seen = new HashSet<>();
        String t = type;
        while (t != null && !isJmcOrJdk(t) && seen.add(t)) {
            if (declaresField(t, name)) {
                return null;
            }
            t = header(t).superName;
        }
        return t != null && ModelledClasses.isVector(t) ? t : null;
    }

    private boolean declaresField(String type, String name) {
        ClassReader reader = type.equals(transformed.getClassName()) ? transformed : reader(type);
        boolean[] found = new boolean[1];
        if (reader != null) {
            reader.accept(
                    new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public FieldVisitor visitField(
                                int access,
                                String field,
                                String descriptor,
                                String signature,
                                Object value) {
                            found[0] |= field.equals(name);
                            return null;
                        }
                    },
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        return found[0];
    }

    private static boolean isJmcOrJdk(String type) {
        return type.startsWith("java/") || type.startsWith("org/mpi_sws/jmc/api/");
    }

    /** Whether values of the replacement can be used as values of the replaced type. */
    boolean extendsReplaced(String replacement, String replaced) {
        return isAssignable(replaced, replacement);
    }

    /**
     * Whether a class is {@code ForkJoinWorkerThread} or extends it. Such a class stays a {@code
     * Thread} and is no {@code JmcThread} after instrumentation.
     *
     * @param type the internal name of a class
     * @return whether its objects are threads of a fork-join pool
     */
    boolean isForkJoinThread(String type) {
        Set<String> seen = new HashSet<>();
        for (String t = type; t != null && seen.add(t); t = header(t).superName) {
            if (t.equals(FORK_JOIN_THREAD)) {
                return true;
            }
            if (t.startsWith("java/")) {
                return false;
            }
        }
        return false;
    }

    /** The class or interface that declares a method that {@code type} has, or null if none is found. */
    String declaring(String type, String name, String descriptor) {
        Set<String> seen = new HashSet<>();
        Deque<String> open = new ArrayDeque<>();
        open.add(type);
        while (!open.isEmpty()) {
            String t = open.remove();
            if (seen.add(t)) {
                if (declares(t, name, descriptor)) {
                    return t;
                }
                if (!name.equals("<init>")) {
                    open.addAll(parents(t));
                }
            }
        }
        return null;
    }

    private List<String> parents(String type) {
        Header h = header(type);
        List<String> parents = new ArrayList<>();
        if (h.superName != null) {
            parents.add(h.superName);
        }
        parents.addAll(Arrays.asList(h.interfaces));
        return parents;
    }

    /** Whether the class file has the method; a loaded class can show it with other types. */
    private boolean declares(String type, String name, String descriptor) {
        return methods.computeIfAbsent(type, this::readMethods).contains(name + descriptor);
    }

    /** The names and descriptors of the methods that others can call or override. */
    private Set<String> readMethods(String type) {
        if (type.equals(transformed.getClassName())) {
            return readMethods(transformed);
        }
        // For the bootstrap loader the system class loader is asked for the file too.
        boolean shared = loader == null || loader == ClassLoader.getSystemClassLoader();
        Set<String> found = shared ? METHODS_OF_THE_SYSTEM.get(type) : null;
        if (found == null) {
            ClassReader reader = reader(type);
            found = readMethods(reader);
            if (shared && reader != null) {
                METHODS_OF_THE_SYSTEM.put(type, found);
            }
        }
        return found;
    }

    private static Set<String> readMethods(ClassReader reader) {
        Set<String> found = new HashSet<>();
        if (reader != null) {
            reader.accept(
                    new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public MethodVisitor visitMethod(
                                int access,
                                String name,
                                String descriptor,
                                String signature,
                                String[] exceptions) {
                            if ((access & Opcodes.ACC_PRIVATE) == 0) {
                                found.add(name + descriptor);
                            }
                            return null;
                        }
                    },
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        return found;
    }

    private boolean isInstrumented(String type) {
        if (type.equals(transformed.getClassName())) {
            return true;
        }
        Boolean known = instrumented.get(type);
        if (known == null) {
            known = inScope.test(type.replace('/', '.')) && !isLeftUnchanged(type);
            instrumented.put(type, known);
        }
        return known;
    }

    private boolean isLeftUnchanged(String type) {
        ClassReader reader = reader(type);
        return reader != null && isLeftUnchanged(reader);
    }

    private Header header(String type) {
        Header known = headers.get(type);
        if (known == null) {
            Class<?> c = loaded.apply(type.replace('/', '.'));
            known = c != null ? header(c) : read(type);
            headers.put(type, known);
        }
        return known;
    }

    /** Of a loaded class; its superclass and interfaces are loaded too, and are recorded with it. */
    private Header header(Class<?> c) {
        List<String> interfaces = new ArrayList<>();
        for (Class<?> i : c.getInterfaces()) {
            interfaces.add(record(i));
        }
        String superName = c.getSuperclass() == null ? null : record(c.getSuperclass());
        return new Header(c.isInterface(), superName, interfaces.toArray(new String[0]));
    }

    private String record(Class<?> c) {
        String type = c.getName().replace('.', '/');
        if (!headers.containsKey(type)) {
            headers.put(type, header(c));
        }
        return type;
    }

    private Header read(String type) {
        boolean instrumented = inScope.test(type.replace('/', '.'));
        Header fromFile = readFile(type, instrumented);
        if (fromFile != null) {
            return fromFile;
        }
        if (!instrumented) {
            try {
                Class<?> found = Class.forName(type.replace('/', '.'), false, loader);
                // A class that is loaded here is not shown to the agent.
                JmcOutsideUseScan.check(found);
                return header(found);
            } catch (ClassNotFoundException | LinkageError e) {
                return UNKNOWN;
            }
        }
        return UNKNOWN;
    }

    /** The header in the class file, or null if there is none that ASM can read. */
    private Header readFile(String type, boolean inScope) {
        ClassReader reader = reader(type);
        return reader == null ? null : header(reader, inScope && !isLeftUnchanged(reader));
    }

    /** The class file, or null if there is none that ASM can read. */
    private ClassReader reader(String type) {
        Optional<ClassReader> known = readers.get(type);
        if (known == null) {
            known = Optional.ofNullable(readClassFile(type));
            readers.put(type, known);
        }
        return known.orElse(null);
    }

    private ClassReader readClassFile(String type) {
        String file = type + ".class";
        try (InputStream in =
                loader == null
                        ? ClassLoader.getSystemResourceAsStream(file)
                        : loader.getResourceAsStream(file)) {
            if (in == null) {
                return null;
            }
            return new ClassReader(in);
        } catch (Throwable e) {
            // Not readable, not a class file, or of a version that ASM does not know. The loader can
            // be code of the program and throw anything; if that left the transformation, the class
            // being transformed would run uninstrumented.
            return null;
        }
    }

    private static Header header(ClassReader reader, boolean instrumented) {
        String superName = reader.getSuperName();
        if (instrumented && superName != null) {
            superName = instrumentedSuperName(superName);
        }
        boolean isInterface = (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0;
        return new Header(isInterface, superName, reader.getInterfaces());
    }

    /**
     * Whether the agent leaves a class of its scope as it is, because of the annotation or a
     * finalizer. (It leaves an enum too, whose superclass no visitor replaces.)
     */
    private static boolean isLeftUnchanged(ClassReader reader) {
        JmcIgnoreFinalizerVisitor finalizer = new JmcIgnoreFinalizerVisitor(null);
        JmcIgnoreVisitor ignore = new JmcIgnoreVisitor(finalizer);
        reader.accept(
                ignore, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return ignore.hasIgnoreAnnotation() || finalizer.hasFinalizer();
    }

    /** The superclass that the visitors write for a class that extends {@code superName}. */
    private static String instrumentedSuperName(String superName) {
        String[] written = new String[1];
        ClassVisitor end =
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public void visit(
                            int version,
                            int access,
                            String name,
                            String signature,
                            String superName,
                            String[] interfaces) {
                        written[0] = superName;
                    }
                };
        JmcVisitor.replaceLibraryClasses(end)
                .visit(Opcodes.V17, 0, "C", null, superName, null);
        return written[0];
    }
}
