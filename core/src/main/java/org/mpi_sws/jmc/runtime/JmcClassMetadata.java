package org.mpi_sws.jmc.runtime;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a class looked like before JMC instrumented it, and which of its static fields are still
 * {@code final} afterwards.
 *
 * <p>The agent records one instance per instrumented class when it runs with managed static
 * initialization ({@code jmcManagedStatics=on}), from the exact class file it received and the
 * class file it returned. Instrumentation removes {@code final} from static fields that JMC
 * assigns at the first use of the class in an execution, and adds, renames or retypes members; the
 * instrumented class itself carries no trace of that. This record is how the runtime answers
 * questions about the original class, for example whether a field was declared {@code final}.
 *
 * <p>Records are kept per defining class loader and binary class name. The loader is held weakly
 * and compared by identity; no method of the loader is called. A record holds names, descriptors
 * and access flags only, never a {@link Class} or a loader. Records are never cleared between
 * runs: a class is transformed once per JVM, so a later run could not get its record again. A
 * class has no record if the agent did not transform it, if it is an enum, a class with a
 * finalizer or one that opted out (these get at most calls to {@link StaticInit}), or if the agent
 * ran without managed static initialization.
 */
public final class JmcClassMetadata {

    /** Name of the generated method that stores the preparation values into the static fields. */
    public static final String STATIC_RESET_NAME = "$jmc$staticReset";

    /**
     * Name prefix of the generated private methods that hold the stores of {@value
     * #STATIC_RESET_NAME} when a class has too many static fields for one method; an index follows
     * the prefix.
     */
    public static final String STATIC_RESET_PART_PREFIX = "$jmc$staticReset$";

    /** Name of the generated method that holds the body of the original static initializer. */
    public static final String STATIC_INIT_BODY_NAME = "$jmc$staticInitBody";

    /**
     * Name of the constant by which the agent marks an interface with a static initializer. The
     * fields of an interface are final, so they cannot be set again; their use is refused.
     */
    public static final String INTERFACE_MARK = "$jmc$interfaceWithInitializer";

    /** Descriptor of every generated method. */
    public static final String STATIC_HELPER_DESCRIPTOR = "()V";

    /**
     * Name of the system property through which the agent publishes its mode ({@code on}/{@code
     * off}).
     */
    public static final String MANAGED_STATICS_PROPERTY = "jmc.managedStatics";

    /**
     * A field or method of a class file.
     *
     * @param method {@code true} for a method, {@code false} for a field
     * @param access the access flags as stored in the class file
     * @param name the member's name
     * @param descriptor the member's descriptor
     */
    public record Member(boolean method, int access, String name, String descriptor) {

        /**
         * Returns the key under which this member appears in the sets of this class.
         *
         * @return {@link JmcClassMetadata#key(String, String)} of the name and descriptor
         */
        public String key() {
            return JmcClassMetadata.key(name, descriptor);
        }
    }

    /** Records per defining loader, then per binary class name. */
    private static final ConcurrentHashMap<LoaderKey, Map<String, JmcClassMetadata>> RECORDS =
            new ConcurrentHashMap<>();

    /** Receives the keys of loaders that were collected, so their records can be dropped. */
    private static final ReferenceQueue<ClassLoader> COLLECTED = new ReferenceQueue<>();

    /** The binary name of the class. */
    private final String binaryName;

    /** The fields and methods of the class file the agent received, in class-file order. */
    private final List<Member> originalMembers;

    /** Keys of the fields, static or not, that were {@code final} in the received class file. */
    private final Set<String> originalFinalFields;

    /** Keys of the static fields that are {@code final} in the class file the agent returned. */
    private final Set<String> emittedFinalStaticFields;

    /**
     * Original members that the returned class file no longer declares under the same name and
     * descriptor (renamed or retyped by the instrumentation), as {@link Member#key()} prefixed
     * with {@code "method "} or {@code "field "}.
     */
    private final Set<String> changedMembers;

    /** Whether the returned class declares the generated reset method. */
    private final boolean declaresStaticReset;

    /** Whether the returned class declares the generated initializer-body method. */
    private final boolean declaresStaticInitBody;

    /**
     * Creates a record. The collections are copied.
     *
     * @param binaryName the binary name of the class
     * @param originalMembers the members of the received class file, in class-file order
     * @param originalFinalFields keys of the fields that were {@code final} in the received file
     * @param emittedFinalStaticFields keys of the static fields that are {@code final} in the
     *     returned file
     * @param changedMembers the original members missing from the returned file, see {@link
     *     #isChangedMember}
     * @param declaresStaticReset whether the returned class declares {@value #STATIC_RESET_NAME}
     * @param declaresStaticInitBody whether the returned class declares {@value
     *     #STATIC_INIT_BODY_NAME}
     */
    public JmcClassMetadata(
            String binaryName,
            List<Member> originalMembers,
            Set<String> originalFinalFields,
            Set<String> emittedFinalStaticFields,
            Set<String> changedMembers,
            boolean declaresStaticReset,
            boolean declaresStaticInitBody) {
        this.binaryName = binaryName;
        this.originalMembers = List.copyOf(originalMembers);
        this.originalFinalFields = Set.copyOf(originalFinalFields);
        this.emittedFinalStaticFields = Set.copyOf(emittedFinalStaticFields);
        this.changedMembers = Set.copyOf(changedMembers);
        this.declaresStaticReset = declaresStaticReset;
        this.declaresStaticInitBody = declaresStaticInitBody;
    }

    /**
     * Builds the key of a member from its name and descriptor.
     *
     * @param name the member's name
     * @param descriptor the member's descriptor
     * @return the name, a dot, and the descriptor. A dot can occur neither in a member name nor
     *     in a descriptor of a class file, so two different members never have the same key
     */
    public static String key(String name, String descriptor) {
        return name + "." + descriptor;
    }

    /**
     * Stores the record of a class, replacing an earlier record of the same loader and name (a
     * redefinition).
     *
     * @param loader the defining loader of the class; {@code null} for the bootstrap loader
     * @param metadata the record
     */
    public static void record(ClassLoader loader, JmcClassMetadata metadata) {
        LoaderKey stale;
        while ((stale = (LoaderKey) COLLECTED.poll()) != null) {
            RECORDS.remove(stale);
        }
        RECORDS.computeIfAbsent(new LoaderKey(loader, COLLECTED), k -> new ConcurrentHashMap<>())
                .put(metadata.binaryName, metadata);
    }

    /**
     * Looks up the record of a class.
     *
     * @param loader the defining loader of the class; {@code null} for the bootstrap loader
     * @param binaryName the binary name of the class
     * @return the record, or {@code null} if the agent recorded none for this loader and name
     */
    public static JmcClassMetadata lookup(ClassLoader loader, String binaryName) {
        Map<String, JmcClassMetadata> ofLoader = RECORDS.get(new LoaderKey(loader, null));
        return ofLoader == null ? null : ofLoader.get(binaryName);
    }

    /**
     * Returns the binary name of the class.
     *
     * @return the binary name
     */
    public String getBinaryName() {
        return binaryName;
    }

    /**
     * Returns the fields and methods of the class file the agent received.
     *
     * @return the original members, in class-file order (unmodifiable)
     */
    public List<Member> getOriginalMembers() {
        return originalMembers;
    }

    /**
     * Tells whether a field was {@code final} in the class file the agent received.
     *
     * @param name the field's name
     * @param descriptor the field's descriptor in the received class file
     * @return {@code true} if the field was declared {@code final}
     */
    public boolean wasFinal(String name, String descriptor) {
        return originalFinalFields.contains(key(name, descriptor));
    }

    /**
     * Tells whether a static field is {@code final} in the class file the agent returned. Such a
     * field is never re-assigned by JMC.
     *
     * @param name the field's name
     * @param descriptor the field's descriptor in the returned class file (a retyped field has its
     *     new descriptor there)
     * @return {@code true} if the instrumented class declares the static field as {@code final}
     */
    public boolean isEmittedFinalStatic(String name, String descriptor) {
        return emittedFinalStaticFields.contains(key(name, descriptor));
    }

    /**
     * Returns the keys of the fields that were {@code final} in the received class file.
     *
     * @return the keys (unmodifiable)
     */
    public Set<String> getOriginalFinalFields() {
        return originalFinalFields;
    }

    /**
     * Returns the keys of the static fields that are {@code final} in the returned class file.
     *
     * @return the keys (unmodifiable)
     */
    public Set<String> getEmittedFinalStaticFields() {
        return emittedFinalStaticFields;
    }

    /**
     * Tells whether an original member is missing from the returned class file under its
     * original name and descriptor, that is, whether the instrumentation renamed or retyped it.
     *
     * @param method {@code true} for a method, {@code false} for a field
     * @param name the member's original name
     * @param descriptor the member's original descriptor
     * @return {@code true} if the instrumented class does not declare this member
     */
    public boolean isChangedMember(boolean method, String name, String descriptor) {
        return changedMembers.contains(changedKey(method, name, descriptor));
    }

    /**
     * Tells whether the instrumentation renamed or retyped any original member.
     *
     * @return {@code true} if at least one original member is missing from the returned file
     */
    public boolean hasChangedMembers() {
        return !changedMembers.isEmpty();
    }

    /**
     * Builds an element of the changed-member set.
     *
     * @param method {@code true} for a method, {@code false} for a field
     * @param name the member's original name
     * @param descriptor the member's original descriptor
     * @return the element
     */
    public static String changedKey(boolean method, String name, String descriptor) {
        return (method ? "method " : "field ") + key(name, descriptor);
    }

    /**
     * Tells whether the instrumented class itself declares the generated reset method. A
     * subclass does not inherit the answer of its superclass.
     *
     * @return {@code true} if the class declares {@value #STATIC_RESET_NAME}
     */
    public boolean declaresStaticReset() {
        return declaresStaticReset;
    }

    /**
     * Tells whether the instrumented class itself declares the generated initializer-body method.
     *
     * @return {@code true} if the class declares {@value #STATIC_INIT_BODY_NAME}
     */
    public boolean declaresStaticInitBody() {
        return declaresStaticInitBody;
    }

    /**
     * Map key for a class loader: weak, compared by identity, and never calling a method of the
     * loader (a loader can be a class of the program under test).
     */
    private static final class LoaderKey extends WeakReference<ClassLoader> {

        /** Whether this key stands for the bootstrap loader, which has no object. */
        private final boolean bootstrap;

        /** The identity hash of the loader, fixed at construction; 0 for the bootstrap loader. */
        private final int hash;

        /**
         * @param loader the loader, or {@code null} for the bootstrap loader
         * @param queue the queue the key is enqueued on once the loader is collected, or {@code
         *     null} for a key used only for a lookup
         */
        LoaderKey(ClassLoader loader, ReferenceQueue<ClassLoader> queue) {
            super(loader, queue);
            this.bootstrap = loader == null;
            this.hash = loader == null ? 0 : System.identityHashCode(loader);
        }

        /**
         * Returns the identity hash of the loader, taken when the key was created, so that the
         * key stays in its bucket after the loader is collected and no method of the loader runs.
         *
         * @return the stored identity hash, or 0 for the bootstrap loader
         */
        @Override
        public int hashCode() {
            return hash;
        }

        /**
         * Compares by loader identity. A key whose loader was collected equals only itself.
         *
         * @param other the object to compare with
         * @return {@code true} if both keys stand for the same loader
         */
        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof LoaderKey)) {
                return false;
            }
            LoaderKey that = (LoaderKey) other;
            if (bootstrap || that.bootstrap) {
                return bootstrap && that.bootstrap;
            }
            ClassLoader mine = get();
            return mine != null && mine == that.get();
        }
    }
}
