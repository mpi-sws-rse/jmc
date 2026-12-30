package org.mpi_sws.jmc.mp.obligation;

import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * The part of the JDK that the code of a process may use: methods whose result is a function of their arguments and of
 * the objects they are given, and that call back only what {@link CodeScan} follows. Whatever is not listed is refused.
 * The same for the classes of JMC, see {@link #notOfJmc}.
 *
 * <p>Not listed, besides random values, clocks and threads:
 * <ul>
 * <li>what can show the identity of an object. The code of the program cannot read the message of an exception, so its
 *     constructors may take any object. {@link CodeScan} looks at {@code hashCode} and {@code toString} itself.</li>
 * <li>collections whose order depends on hash codes: {@code HashMap}, {@code HashSet}, {@code Map.of}, {@code Set.of}
 *     and the like. So each {@code Set}, {@code Map} and {@code Collection} that the code can have is one of the listed
 *     classes with an order, or of the program. {@link #callsEquals} has a further condition for these.</li>
 * <li>what can initialise a class that it is given as a {@link Class}: {@code Enum.valueOf(Class, String)}, {@code
 *     EnumSet}, {@code EnumMap}, reflection. The call of the first that the compiler puts in the {@code
 *     valueOf(String)} of an enum is allowed: that enum has begun. Of what is listed, these have to do with a {@code
 *     Class}: {@code getClass} and {@code getDeclaringClass}, whose object exists, so that its class has begun; {@code
 *     isInstance}, {@code cast}, and {@code Arrays.copyOf} and {@code copyOfRange} with the class of an array, which
 *     initialise nothing; {@code SwitchBootstraps}, whose classes are those of its arguments and of the type of the
 *     call, which {@link CodeScan} counts as used.</li>
 * <li>what depends on the character set, language, time zone, properties or options of the JVM.</li>
 * </ul>
 */
final class JdkFunctions {

    private static final String ALL = "*";
    private static final String COLLECTION = "<init> size isEmpty contains add remove clear ";
    private static final String ORDER = "iterator forEach removeIf toArray addAll ";
    private static final String LIST = COLLECTION + ORDER + "of copyOf equals get set indexOf lastIndexOf subList"
            + " sort replaceAll listIterator ";
    private static final String DEQUE = COLLECTION + ORDER + "addFirst addLast offer offerFirst offerLast poll"
            + " pollFirst pollLast peek peekFirst peekLast element getFirst getLast removeFirst removeLast push pop"
            + " descendingIterator ";
    private static final String MAP = "<init> get put containsKey getOrDefault putIfAbsent remove size isEmpty clear"
            + " replace merge compute computeIfAbsent computeIfPresent ";
    private static final String MAP_ORDER = "keySet values entrySet forEach replaceAll putAll ";
    private static final String THROWABLE = "<init>";

    /** By class, the names of the methods and constructors, or {@link #ALL} with the static fields. */
    private static final Map<String, String> ALLOWED = new TreeMap<>(Map.ofEntries(
            Map.entry("java/lang/Object", "<init> equals getClass"),
            Map.entry("java/lang/Class", "isInstance cast"),
            Map.entry("java/lang/Enum", "<init> name ordinal toString compareTo equals getDeclaringClass"),
            Map.entry("java/lang/Record", "<init>"),
            Map.entry("java/lang/Number", "<init> byteValue shortValue intValue longValue floatValue doubleValue"),
            Map.entry("java/lang/Boolean", ALL), Map.entry("java/lang/Character", ALL),
            Map.entry("java/lang/Byte", ALL), Map.entry("java/lang/Short", ALL), Map.entry("java/lang/Integer", ALL),
            Map.entry("java/lang/Long", ALL), Map.entry("java/lang/Float", ALL), Map.entry("java/lang/Double", ALL),
            Map.entry("java/lang/Math", "abs max min signum floorDiv floorMod addExact subtractExact multiplyExact"
                    + " negateExact incrementExact decrementExact toIntExact absExact"),
            Map.entry("java/math/BigInteger", ALL), Map.entry("java/math/BigDecimal", ALL),
            Map.entry("java/math/MathContext", ALL), Map.entry("java/math/RoundingMode", ALL),
            Map.entry("java/lang/String", "<init> length isEmpty isBlank charAt codePointAt equals equalsIgnoreCase"
                    + " compareTo compareToIgnoreCase hashCode toString startsWith endsWith indexOf lastIndexOf"
                    + " contains substring concat replace strip trim repeat split toCharArray valueOf copyValueOf"
                    + " join"),
            Map.entry("java/lang/CharSequence", "length charAt isEmpty"),
            Map.entry("java/lang/StringBuilder", "<init> append insert length charAt isEmpty reverse toString setLength"
                    + " setCharAt deleteCharAt delete replace indexOf substring"),
            Map.entry("java/lang/System", "arraycopy"),
            Map.entry("java/lang/AutoCloseable", "close"), Map.entry("java/lang/Comparable", "compareTo"),
            Map.entry("java/lang/Runnable", "run"),
            Map.entry("java/util/Objects", "requireNonNull requireNonNullElse requireNonNullElseGet equals isNull"
                    + " nonNull checkIndex compare"),
            Map.entry("java/util/Comparator", ALL),
            Map.entry("java/util/Optional", "of ofNullable empty get isPresent isEmpty ifPresent ifPresentOrElse orElse"
                    + " orElseGet orElseThrow map flatMap filter or equals"),
            Map.entry("java/util/Iterator", "hasNext next remove"),
            Map.entry("java/util/ListIterator", "hasNext next hasPrevious previous nextIndex previousIndex set add"
                    + " remove"),
            Map.entry("java/util/Collection", COLLECTION + ORDER), Map.entry("java/util/Set", COLLECTION + ORDER),
            Map.entry("java/util/LinkedHashSet", COLLECTION + ORDER),
            Map.entry("java/util/List", LIST), Map.entry("java/util/ArrayList", LIST),
            Map.entry("java/util/Queue", DEQUE), Map.entry("java/util/Deque", DEQUE),
            Map.entry("java/util/ArrayDeque", DEQUE),
            Map.entry("java/util/Map", MAP + MAP_ORDER),
            Map.entry("java/util/LinkedHashMap", MAP + MAP_ORDER), Map.entry("java/util/TreeMap", MAP + MAP_ORDER),
            Map.entry("java/util/Map$Entry", "getKey getValue"),
            Map.entry("java/util/Collections", "emptyList singletonList unmodifiableList reverse sort swap nCopies"),
            Map.entry("java/util/Arrays", "asList copyOf copyOfRange equals fill sort"),
            Map.entry("java/lang/Throwable", THROWABLE), Map.entry("java/lang/Exception", THROWABLE),
            Map.entry("java/lang/Error", THROWABLE), Map.entry("java/lang/RuntimeException", THROWABLE),
            Map.entry("java/lang/AssertionError", THROWABLE), Map.entry("java/lang/ArithmeticException", THROWABLE),
            Map.entry("java/lang/ClassCastException", THROWABLE),
            Map.entry("java/lang/IllegalArgumentException", THROWABLE),
            Map.entry("java/lang/IllegalStateException", THROWABLE),
            Map.entry("java/lang/IndexOutOfBoundsException", THROWABLE),
            Map.entry("java/lang/IncompatibleClassChangeError", THROWABLE),
            Map.entry("java/lang/NullPointerException", THROWABLE),
            Map.entry("java/lang/UnsupportedOperationException", THROWABLE),
            Map.entry("java/util/NoSuchElementException", THROWABLE),
            // What the compiler makes for lambdas, texts, records and switches; what it gives them is followed.
            Map.entry("java/lang/invoke/LambdaMetafactory", "metafactory altMetafactory"),
            Map.entry("java/lang/invoke/StringConcatFactory", "makeConcat makeConcatWithConstants"),
            Map.entry("java/lang/runtime/ObjectMethods", "bootstrap"),
            Map.entry("java/lang/runtime/SwitchBootstraps", "typeSwitch enumSwitch")));

    /**
     * Methods of the classes above that are not allowed: random values, properties of the JVM, the bits of a NaN,
     * which the JVM may choose.
     */
    private static final Set<String> EXCEPT = Set.of("java/math/BigInteger.isProbablePrime",
            "java/math/BigInteger.nextProbablePrime", "java/math/BigInteger.probablePrime",
            "java/lang/Boolean.getBoolean", "java/lang/Integer.getInteger", "java/lang/Long.getLong",
            "java/lang/Double.doubleToRawLongBits", "java/lang/Float.floatToRawIntBits",
            // Since JDK 20.
            "java/lang/Float.floatToFloat16", "java/lang/Float.float16ToFloat");

    /** Superclasses of the JDK that a class of the program may have, besides the listed throwables. */
    private static final Set<String> SUPERCLASSES = Set.of("java/lang/Object", "java/lang/Enum", "java/lang/Record");

    /**
     * What the code of a process may use of JMC, by class: fields, and methods with the types of their parameters. What
     * shows the structure of a term is not among it: in a run a term can be {@code x + 0} where the program has {@code
     * 0}. So neither is {@code times(SymInt)}, which throws an exception if no factor is a constant.
     */
    private static final Map<String, List<String>> OF_JMC = new TreeMap<>(Map.of(
            "org/mpi_sws/jmc/mp/obligation/StateMachine", List.of("operation(State)", "next(State, Value)"),
            "org/mpi_sws/jmc/mp/obligation/Operation", List.of("send(String, Value)", "receive(String[])",
                    "tryReceive(String[])", "choose(Value[])", "stop()"),
            "org/mpi_sws/jmc/mp/obligation/State", List.of("of(String, SymInt[])", "of(String, List)", "control()",
                    "get(int)", "data()", "isError()", "ERR"),
            "org/mpi_sws/jmc/mp/obligation/Value", List.of("of(String, SymInt[])", "of(String, List)", "kind()",
                    "get(int)", "data()", "isBottom()", "BOTTOM"),
            "org/mpi_sws/jmc/mp/symbolic/SymInt", List.of("of(long)", "of(BigInteger)", "plus(SymInt)", "plus(long)",
                    "minus(SymInt)", "minus(long)", "negate()", "times(long)", "times(BigInteger)", "eq(SymInt)",
                    "eq(long)", "ne(SymInt)", "ne(long)", "lt(SymInt)", "lt(long)", "le(SymInt)", "le(long)",
                    "gt(SymInt)", "gt(long)", "ge(SymInt)", "ge(long)"),
            "org/mpi_sws/jmc/mp/symbolic/SymBool", List.of("of(boolean)", "not()", "and(SymBool)", "or(SymBool)"),
            "org/mpi_sws/jmc/api/mp/Symbolic", List.of("eval(SymBool)", "check(SymBool)", "check(SymBool, String)"),
            "org/mpi_sws/jmc/api/util/statements/JmcAssert", List.of("check(boolean)", "check(boolean, String)")));

    private JdkFunctions() {}

    /**
     * Why the code of a process may not use a member of a class of JMC.
     *
     * @param name its name; {@code null} for a use of the class only, which is never allowed
     * @param descriptor its descriptor, or {@code null}
     * @return what is not on the list, or {@code null}: the class and the name, with the parameters if another method
     *     of the name is on it
     */
    static String notOfJmc(String internalName, String name, String descriptor) {
        String owner = internalName.replace('/', '.');
        if (name == null) {
            return owner;
        }
        List<String> listed = OF_JMC.getOrDefault(internalName, List.of());
        String member = name + (descriptor == null || !descriptor.startsWith("(") ? "" : MethodType
                .fromMethodDescriptorString(descriptor, JdkFunctions.class.getClassLoader()).parameterList().stream()
                .map(Class::getSimpleName).collect(Collectors.joining(", ", "(", ")")));
        return listed.contains(member) ? null
                : owner + "." + (listed.stream().anyMatch(m -> m.startsWith(name + "(")) ? member : name);
    }

    /** Whether the code of a process may use a method, constructor or field of the JDK. */
    static boolean isAllowed(ClassCode.Ref ref) {
        String names = ref.owner().startsWith("java/util/function/") ? ALL : ALLOWED.get(ref.owner());
        if (names == null || EXCEPT.contains(ref.owner() + "." + ref.name())
                // Of bytes: by the character set of the JVM.
                || ref.owner().equals("java/lang/String") && ref.descriptor().contains("[B")
                || ref.descriptor().contains("Ljava/util/Random;") || ref.descriptor().contains("java/util/stream/")
                || ref.descriptor().matches("\\(.*Ljava/(util/(Set|SortedMap)|lang/Iterable);.*\\).*")) {
            return false;
        }
        if (ref.use() == ClassCode.Use.FIELD || ref.use() == ClassCode.Use.STATIC_FIELD) {
            return ref.use() == ClassCode.Use.STATIC_FIELD && names.equals(ALL);
        }
        // The text of any object, which can show its identity.
        boolean text = ref.descriptor().contains("Ljava/lang/Object;")
                && (ref.owner().equals("java/lang/String") || ref.owner().equals("java/lang/StringBuilder"))
                && !ref.name().equals("equals");
        return !text && (names.equals(ALL) || Set.of(names.split(" ")).contains(ref.name()));
    }

    /**
     * Whether a class is a listed collection that calls {@code equals}, {@code hashCode} or {@code compareTo} of its
     * elements by itself. Where hash codes collide, the order of these calls depends on the identity of objects; so
     * {@link CodeScan} allows it only if no class of the program has such a method of its own.
     */
    static boolean callsEquals(String internalName) {
        return Set.of("java/util/LinkedHashMap", "java/util/LinkedHashSet", "java/util/TreeMap").contains(internalName);
    }

    /** Whether a class of the program may have this superclass. */
    static boolean isSuperclass(String internalName) {
        return SUPERCLASSES.contains(internalName) || THROWABLE.equals(ALLOWED.get(internalName));
    }

    /** The list, for the documentation. */
    static String text() {
        StringBuilder jmc = new StringBuilder();
        StringBuilder out = new StringBuilder("java.util.function.*: *");
        ALLOWED.forEach((c, names) -> out.append('\n').append(c.replace('/', '.')).append(": ").append(names.trim()));
        OF_JMC.forEach((c, names) -> jmc.append('\n').append(c.replace('/', '.')).append(": ")
                .append(String.join(" ", names)));
        return out.append("\nexcept ").append(String.join(", ", new java.util.TreeSet<>(EXCEPT)).replace('/', '.'))
                .append(", and what takes a java.util.Random, Set, SortedMap or"
                        + " java.lang.Iterable, gives a stream, makes the text of an Object, or a String of bytes")
                .append(jmc).toString();
    }
}
