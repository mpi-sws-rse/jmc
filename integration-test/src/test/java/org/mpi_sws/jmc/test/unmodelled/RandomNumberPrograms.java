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
            case "randomUUID" -> UUID.randomUUID();
            case "::randomUUID" -> {
                Supplier<UUID> id = UUID::randomUUID;
                id.get();
            }
            default -> throw new IllegalArgumentException(program);
        }
    }
}
