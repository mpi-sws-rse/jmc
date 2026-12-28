package org.mpi_sws.jmc.agent.visitors;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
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
 * whose initializer the agent moves. It does not count if the declaring class is an interface, an
 * enum, a class with a finalizer or a class marked to be ignored (the JVM initializes these), or
 * if the field is final with a constant value. A class file inside the packages that cannot be
 * read counts; one outside them does not: if that class is ever loaded, it is scanned itself.
 *
 * <p>Not seen: an access by reflection, by a method or variable handle that is looked up at run
 * time, or by native code.
 */
public final class JmcOutsideUseScan {

    private static final String IGNORE = "Lorg/mpi_sws/jmc/annotations/JmcIgnoreInstrumentation;";

    private static final int FIELDREF = 9;

    /** What the scan needs of a class file. */
    private static final class Info {
        boolean readable;
        boolean jvmInitialized;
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

    /** Whether a class is inside the packages, once the agent has started with the option. */
    private static volatile Predicate<String> scope;

    /** Whether a class inside the packages that was loaded without the agent is reported. */
    private static volatile boolean reportsInside;

    private JmcOutsideUseScan() {}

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
     * Scans a class that the JVM has loaded without showing it to the agent, with the classes and
     * interfaces above it, and reports a use that counts. A class inside the packages is reported
     * as not instrumented. A class whose loader does not give its class file is not scanned. Does
     * nothing before {@link #start}.
     *
     * @param loaded the class
     */
    public static void check(Class<?> loaded) {
        if (scope == null) {
            return;
        }
        checkOne(loaded);
        if (loaded.getSuperclass() != null) {
            check(loaded.getSuperclass());
        }
        for (Class<?> implemented : loaded.getInterfaces()) {
            check(implemented);
        }
    }

    private static void checkOne(Class<?> loaded) {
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
            if (reportsInside) {
                JmcRefusal.classNotInstrumented(name);
            }
            return;
        }
        byte[] classFile;
        try (InputStream in = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (in == null) {
                return;
            }
            classFile = in.readAllBytes();
        } catch (IOException | RuntimeException e) {
            return;
        }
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
        String field;
        try {
            field = find(classFile, loader, inScope);
        } catch (RuntimeException e) {
            // For example a class file of a version that cannot be read here.
            JmcRefusal.outsideClassUsesStatic(name, null);
            return;
        }
        if (field != null) {
            JmcRefusal.outsideClassUsesStatic(name, field);
        }
    }

    /**
     * Whether a class is never scanned: a class of the JDK, or one of JMC itself other than its
     * tests and example programs. Such a class cannot name a class of the program.
     *
     * @param loader the loader that defines the class
     * @param name the name of the class, with dots
     * @return {@code true} if the class is left out
     */
    public static boolean isLeftOut(ClassLoader loader, String name) {
        if (loader == null || loader == ClassLoader.getPlatformClassLoader()) {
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
            String declaring = lookUp(owner, name + ':' + descriptor, loader, inScope, 0);
            if (declaring != null && !declaring.isEmpty()) {
                return declaring.replace('/', '.') + '.' + name;
            }
        }
        return null;
    }

    /**
     * The lookup of a field as the JVM does it: the class, then its interfaces, then its
     * superclass.
     *
     * @return the class whose field counts, with slashes; the empty text if the field was found
     *     and does not count; {@code null} if it was not found
     */
    private static String lookUp(
            String type, String field, ClassLoader loader, Predicate<String> inScope, int depth) {
        if (type == null || isPlatformName(type)) {
            return null;
        }
        if (depth > 255) {
            // No class file that the JVM accepts is this deep; nothing is excluded then.
            return type;
        }
        boolean inside = inScope.test(type.replace('/', '.'));
        Info info = info(type, loader);
        if (!info.readable) {
            return inside ? type : null;
        }
        Boolean counts = info.statics.get(field);
        if (counts != null) {
            return inside && counts && !info.jvmInitialized ? type : "";
        }
        if (info.instanceFields.contains(field)) {
            return "";
        }
        for (String implemented : info.interfaces) {
            String found = lookUp(implemented, field, loader, inScope, depth + 1);
            if (found != null) {
                return found;
            }
        }
        return lookUp(info.superName, field, loader, inScope, depth + 1);
    }

    private static boolean isPlatformName(String type) {
        return type.startsWith("java/")
                || type.startsWith("javax/")
                || type.startsWith("jdk/")
                || type.startsWith("sun/")
                || type.startsWith("com/sun/");
    }

    private static Info info(String type, ClassLoader loader) {
        KNOWN.keySet().removeIf(key -> key.get() == null);
        Map<String, Info> known =
                KNOWN.computeIfAbsent(new LoaderKey(loader), l -> new ConcurrentHashMap<>());
        Info info = known.get(type);
        if (info == null) {
            info = read(type, loader);
            known.put(type, info);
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
        } catch (IOException | RuntimeException e) {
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
            }

            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                info.jvmInitialized |= IGNORE.equals(descriptor);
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
                info.jvmInitialized |=
                        name.equals("finalize")
                                && descriptor.equals("()V")
                                && (access & Opcodes.ACC_PROTECTED) != 0;
                return null;
            }
        };
    }
}
