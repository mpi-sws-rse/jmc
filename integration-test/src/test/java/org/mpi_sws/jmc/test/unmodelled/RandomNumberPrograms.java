package org.mpi_sws.jmc.test.unmodelled;

import java.io.Serializable;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

/** Programs that use random numbers of Java. */
public final class RandomNumberPrograms {

    private RandomNumberPrograms() {}

    /** Its constructor calls the one without a seed. */
    private static class Own extends Random {
        private static final long serialVersionUID = 1L;
    }

    /** Only an earlier check or test uses it. */
    static final class Source {
        static final Random RANDOM = new Random();

        private Source() {}
    }

    /** The agent leaves enums out. */
    enum Kind {
        ONE,
        TWO;

        int number() {
            return Source.RANDOM.nextInt();
        }
    }

    /** Has a number of the class Source. */
    static final class Reader {
        static final int NUMBER = Source.RANDOM.nextInt();

        private Reader() {}
    }

    /** Holds what other classes give it. */
    static final class Registry {
        static final List<Random> GENERATORS = new ArrayList<>();
        static Random last = new Random(5);

        private Registry() {}
    }

    /** Leaves its generators in the class before. */
    static final class Giver {
        static final int COUNT = give();

        private Giver() {}

        private static int give() {
            Registry.GENERATORS.add(new Random());
            Registry.last = new Random();
            return Registry.GENERATORS.size();
        }
    }

    /** Only one check uses it, and is the first to do so. */
    static final class UsedInACheck {
        static final Random RANDOM = new Random();

        private UsedInACheck() {}
    }

    /** Only a check under trust uses it. */
    static final class FirstByTrust {
        static final Random RANDOM = new Random();

        private FirstByTrust() {}
    }

    /** Only a check under must uses it. */
    static final class FirstByMust {
        static final Random RANDOM = new Random();

        private FirstByMust() {}
    }

    /** Only a check under mp-state uses it. */
    static final class FirstByState {
        static final Random RANDOM = new Random();

        private FirstByState() {}
    }

    private static Object byReflection(Class<?> type, String field) {
        try {
            return type.getDeclaredField(field).get(null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private interface SerializableSupplier<T> extends Supplier<T>, Serializable {}

    private static List<Integer> numbers() {
        return new ArrayList<>(List.of(1, 2, 3, 4, 5));
    }

    /** Runs one of them. */
    public static void run(String program) {
        switch (program) {
            case "Random" -> new Random().nextInt();
            case "own Random" -> new Own().nextInt();
            case "Random::new" -> {
                Supplier<Random> random = Random::new;
                random.get().nextInt();
            }
            case "serializable Random::new" -> {
                SerializableSupplier<Random> random = Random::new;
                random.get().nextInt();
            }
            case "Math.random" -> Math.random();
            case "StrictMath.random" -> StrictMath.random();
            case "Math::random" -> {
                DoubleSupplier random = Math::random;
                random.getAsDouble();
            }
            case "SecureRandom" -> new SecureRandom().nextInt();
            case "SecureRandom with a seed" -> new SecureRandom(new byte[] {1}).nextInt();
            case "SplittableRandom" -> new SplittableRandom().nextInt();
            case "shuffle" -> Collections.shuffle(numbers());
            case "::shuffle" -> {
                Consumer<List<Integer>> shuffle = Collections::shuffle;
                shuffle.accept(numbers());
            }
            case "RandomGenerator.getDefault" -> RandomGenerator.getDefault().nextInt();
            case "RandomGenerator.of" -> RandomGenerator.of("L64X128MixRandom").nextInt();
            case "SplittableGenerator.of" ->
                    RandomGenerator.SplittableGenerator.of("L64X128MixRandom").nextInt();
            case "thread of a library" ->
                    LibraryThread.run(
                            () -> {
                                Math.random();
                                UUID.randomUUID();
                            });
            case "seeds" -> {
                new Random(5).nextInt();
                new SplittableRandom(5).nextInt();
                Collections.shuffle(numbers(), new Random(5));
                Supplier<Random> random = () -> new Random(5);
                random.get().nextGaussian();
            }
            case "caught" -> {
                try {
                    new Random().nextInt();
                } catch (RuntimeException e) {
                    // the check still ends with it
                }
            }
            case "source" -> Source.RANDOM.nextInt();
            case "source by an enum" -> Kind.ONE.number();
            case "switch on an enum" -> {
                switch (Kind.TWO) {
                    case ONE -> Integer.toString(1);
                    default -> Integer.toString(2);
                }
            }
            case "source by reflection" -> ((Random) byReflection(Source.class, "RANDOM")).nextInt();
            case "reader" -> Integer.toString(Reader.NUMBER);
            case "registry" -> Registry.GENERATORS.get(0).nextInt();
            case "last of the registry" -> Registry.last.nextInt();
            case "used in a check" -> UsedInACheck.RANDOM.nextInt();
            case "first use by trust" -> FirstByTrust.RANDOM.nextInt();
            case "first use by must" -> FirstByMust.RANDOM.nextInt();
            case "first use by mp-state" -> FirstByState.RANDOM.nextInt();
            case "giver" -> Integer.toString(Giver.COUNT);
            case "randomUUID" -> UUID.randomUUID();
            case "::randomUUID" -> {
                Supplier<UUID> id = UUID::randomUUID;
                id.get();
            }
            default -> throw new IllegalArgumentException(program);
        }
    }
}
