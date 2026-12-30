package org.mpi_sws.jmc.agent.visitors;

import java.util.Set;

/**
 * The calls that give the program random numbers of Java, or a generator of them, without a seed of the
 * program. The numbers differ in each execution, so a strategy that repeats executions cannot use them.
 *
 * <p>Not seen: a generator that a library makes; the one of Scala's library in a variable of the type of its class;
 * a static method called through a subclass; a seed that differs in each execution, such as the time; and the hash
 * code of an object.
 *
 * <p>If Scala's library is instrumented, its object {@code scala.util.Random} cannot be made in a check, because it
 * makes a generator without a seed; so {@code javaRandomToRandom} is refused there also for a generator with one.
 */
final class RandomNumberCalls {

    private RandomNumberCalls() {}

    /** Whether the numbers differ in each execution. */
    static boolean isUnseeded(String owner, String name, String descriptor) {
        return switch (owner) {
            case "java/util/Random", "java/util/SplittableRandom", "scala/util/Random" ->
                    name.equals("<init>") && descriptor.equals("()V");
            // also with a seed: the default generator adds it to a random one
            case "java/security/SecureRandom" ->
                    name.equals("<init>") || name.startsWith("getInstance") || name.equals("getSeed");
            case "java/lang/Math", "java/lang/StrictMath" -> name.equals("random");
            case "java/util/Collections" ->
                    name.equals("shuffle") && descriptor.equals("(Ljava/util/List;)V");
            case "java/util/random/RandomGeneratorFactory" ->
                    name.equals("create") && descriptor.startsWith("()");
            // the one generator of Scala's library; the methods of Object give no number
            case "scala/util/Random$" ->
                    !Set.of("javaRandomToRandom", "equals", "hashCode", "toString", "getClass").contains(name);
            case "scala/math/package$" -> name.equals("random");
            // with the interfaces inside it, which have methods of() too
            default ->
                    (owner.equals("java/util/random/RandomGenerator")
                                    || owner.startsWith("java/util/random/RandomGenerator$"))
                            && (name.equals("getDefault") || name.equals("of"));
        };
    }

    /** Whether the call gives an identifier made of random numbers. */
    static boolean isRandomId(String owner, String name) {
        return owner.equals("java/util/UUID") && name.equals("randomUUID");
    }
}
