package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * One machine for each call that must be refused; no run reaches the call. The rows are the deny list of the first
 * scan, written after it was read: S5-TESTS.md 16.
 */
@SuppressWarnings({"deprecation", "removal", "unused"})
class S5ListedCallsTest {

    private record Row(String member, StateMachine machine) {}

    @Test
    void eachCall() {
        List<String> wrong = new ArrayList<>();
        for (Row row : ROWS) {
            Report r = S5ScanTest.run(row.machine(), 1);
            if (r.answer() != Answer.UNSUPPORTED || r.executions() != 0 || !r.toString().contains(row.member())) {
                wrong.add(row.member() + " in " + row.machine().getClass().getSimpleName() + ": " + r.answer().name());
                System.out.println("S5 LISTED " + row.member() + " " + r);
            }
        }
        assertEquals(List.of(), wrong);
    }

    private static final List<Row> ROWS = List.of(
            new Row("java.security.SecureRandom", new M0()),
            new Row("java.util.concurrent.ThreadLocalRandom", new M1()),
            new Row("java.util.random.RandomGeneratorFactory", new M2()),
            new Row("java.time.Clock", new M3()),
            new Row("java.time.InstantSource", new M4()),
            new Row("java.util.concurrent.Executors", new M5()),
            new Row("java.util.concurrent.ThreadPoolExecutor", new M6()),
            new Row("java.util.concurrent.ScheduledThreadPoolExecutor", new M7()),
            new Row("java.util.concurrent.ForkJoinPool", new M8()),
            new Row("java.util.Timer", new M9()),
            new Row("java.lang.ProcessBuilder", new M10()),
            new Row("java.lang.ProcessHandle", new M11()),
            new Row("java.util.ServiceLoader", new M12()),
            new Row("java.lang.reflect.Proxy", new M13()),
            new Row("java.lang.invoke.MethodHandles", new M14()),
            new Row("java.lang.Math.random", new M15()),
            new Row("java.lang.StrictMath.random", new M16()),
            new Row("java.util.UUID.randomUUID", new M17()),
            new Row("java.util.random.RandomGenerator.getDefault", new M18()),
            new Row("java.util.random.RandomGenerator.of", new M19()),
            new Row("java.lang.System.currentTimeMillis", new M20()),
            new Row("java.lang.System.nanoTime", new M21()),
            new Row("java.lang.System.identityHashCode", new M22()),
            new Row("java.util.Calendar.getInstance", new M23()),
            new Row("java.lang.Runtime", new M24()),
            new Row("java.lang.Runtime", new M25()),
            new Row("java.lang.Runtime", new M26()),
            new Row("java.lang.Thread", new M27()),
            new Row("java.util.concurrent.CompletableFuture", new M28()),
            new Row("java.util.concurrent.CompletableFuture", new M29()),
            new Row("java.util.concurrent.CompletableFuture", new M30()),
            new Row("java.lang.Class.forName", new M31()),
            new Row("java.lang.Class.newInstance", new M32()),
            new Row("java.lang.ClassLoader", new M33()),
            new Row("java.lang.reflect.Method.invoke", new M34()),
            new Row("java.lang.reflect.Constructor.newInstance", new M35()),
            new Row("java.util.Random", new M36()),
            new Row("java.util.SplittableRandom", new M37()),
            new Row("java.util.Date", new M38()),
            new Row("java.util.GregorianCalendar", new M39()),
            new Row("java.util.GregorianCalendar", new M40()),
            new Row("java.util.GregorianCalendar", new M41()),
            new Row("java.util.GregorianCalendar", new M42()),
            new Row("java.util.Collections.shuffle", new M43()),
            new Row("java.time.LocalDate.now", new M44()),
            new Row("java.time.chrono.JapaneseDate.now", new M45()),
            new Row("java.time.chrono.IsoChronology", new M46()),
            new Row("java.lang.reflect.Field.get", new M47()),
            new Row("java.lang.reflect.Field.getInt", new M48()),
            new Row("java.util.List.parallelStream", new M49()),
            new Row("java.math.BigInteger.isProbablePrime", new M50()),
            new Row("java.math.BigInteger.nextProbablePrime", new M51()),
            new Row("java.math.BigInteger.probablePrime", new M52()),
            new Row("java.util.stream.IntStream", new M53()));

    private static final class M0 extends S5Loop {
        Object call() throws Exception {
            return new java.security.SecureRandom();
        }
    }

    private static final class M1 extends S5Loop {
        Object call() throws Exception {
            return java.util.concurrent.ThreadLocalRandom.current();
        }
    }

    private static final class M2 extends S5Loop {
        Object call() throws Exception {
            return java.util.random.RandomGeneratorFactory.getDefault();
        }
    }

    private static final class M3 extends S5Loop {
        Object call() throws Exception {
            return java.time.Clock.systemUTC();
        }
    }

    private static final class M4 extends S5Loop {
        Object call() throws Exception {
            return java.time.InstantSource.system();
        }
    }

    private static final class M5 extends S5Loop {
        Object call() throws Exception {
            return java.util.concurrent.Executors.newCachedThreadPool();
        }
    }

    private static final class M6 extends S5Loop {
        Object call() throws Exception {
            return new java.util.concurrent.ThreadPoolExecutor(1, 1, 1, null, null);
        }
    }

    private static final class M7 extends S5Loop {
        Object call() throws Exception {
            return new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        }
    }

    private static final class M8 extends S5Loop {
        Object call() throws Exception {
            return java.util.concurrent.ForkJoinPool.commonPool();
        }
    }

    private static final class M9 extends S5Loop {
        Object call() throws Exception {
            return new java.util.Timer();
        }
    }

    private static final class M10 extends S5Loop {
        Object call() throws Exception {
            return new ProcessBuilder();
        }
    }

    private static final class M11 extends S5Loop {
        Object call() throws Exception {
            return ProcessHandle.current();
        }
    }

    private static final class M12 extends S5Loop {
        Object call() throws Exception {
            return java.util.ServiceLoader.load(Runnable.class);
        }
    }

    private static final class M13 extends S5Loop {
        Object call() throws Exception {
            return java.lang.reflect.Proxy.getInvocationHandler("");
        }
    }

    private static final class M14 extends S5Loop {
        Object call() throws Exception {
            return java.lang.invoke.MethodHandles.lookup();
        }
    }

    private static final class M15 extends S5Loop {
        Object call() throws Exception {
            return Math.random();
        }
    }

    private static final class M16 extends S5Loop {
        Object call() throws Exception {
            return StrictMath.random();
        }
    }

    private static final class M17 extends S5Loop {
        Object call() throws Exception {
            return java.util.UUID.randomUUID();
        }
    }

    private static final class M18 extends S5Loop {
        Object call() throws Exception {
            return java.util.random.RandomGenerator.getDefault();
        }
    }

    private static final class M19 extends S5Loop {
        Object call() throws Exception {
            return java.util.random.RandomGenerator.of("Random");
        }
    }

    private static final class M20 extends S5Loop {
        Object call() throws Exception {
            return System.currentTimeMillis();
        }
    }

    private static final class M21 extends S5Loop {
        Object call() throws Exception {
            return System.nanoTime();
        }
    }

    private static final class M22 extends S5Loop {
        Object call() throws Exception {
            return System.identityHashCode("");
        }
    }

    private static final class M23 extends S5Loop {
        Object call() throws Exception {
            return java.util.Calendar.getInstance();
        }
    }

    private static final class M24 extends S5Loop {
        Object call() throws Exception {
            return Runtime.getRuntime().freeMemory();
        }
    }

    private static final class M25 extends S5Loop {
        Object call() throws Exception {
            return Runtime.getRuntime().totalMemory();
        }
    }

    private static final class M26 extends S5Loop {
        Object call() throws Exception {
            return Runtime.getRuntime().exec("true");
        }
    }

    private static final class M27 extends S5Loop {
        Object call() throws Exception {
            return new Thread();
        }
    }

    private static final class M28 extends S5Loop {
        Object call() throws Exception {
            return java.util.concurrent.CompletableFuture.supplyAsync(null);
        }
    }

    private static final class M29 extends S5Loop {
        Object call() throws Exception {
            return java.util.concurrent.CompletableFuture.runAsync(null);
        }
    }

    private static final class M30 extends S5Loop {
        Object call() throws Exception {
            return java.util.concurrent.CompletableFuture.delayedExecutor(1, null);
        }
    }

    private static final class M31 extends S5Loop {
        Object call() throws Exception {
            return Class.forName("");
        }
    }

    private static final class M32 extends S5Loop {
        Object call() throws Exception {
            return String.class.newInstance();
        }
    }

    private static final class M33 extends S5Loop {
        Object call() throws Exception {
            return ClassLoader.getSystemClassLoader().loadClass("");
        }
    }

    private static final class M34 extends S5Loop {
        Object call() throws Exception {
            return ((java.lang.reflect.Method) null).invoke(null);
        }
    }

    private static final class M35 extends S5Loop {
        Object call() throws Exception {
            return ((java.lang.reflect.Constructor<?>) null).newInstance();
        }
    }

    private static final class M36 extends S5Loop {
        Object call() throws Exception {
            return new java.util.Random();
        }
    }

    private static final class M37 extends S5Loop {
        Object call() throws Exception {
            return new java.util.SplittableRandom();
        }
    }

    private static final class M38 extends S5Loop {
        Object call() throws Exception {
            return new java.util.Date();
        }
    }

    private static final class M39 extends S5Loop {
        Object call() throws Exception {
            return new java.util.GregorianCalendar();
        }
    }

    private static final class M40 extends S5Loop {
        Object call() throws Exception {
            return new java.util.GregorianCalendar((java.util.TimeZone) null);
        }
    }

    private static final class M41 extends S5Loop {
        Object call() throws Exception {
            return new java.util.GregorianCalendar((java.util.Locale) null);
        }
    }

    private static final class M42 extends S5Loop {
        Object call() throws Exception {
            return new java.util.GregorianCalendar(null, (java.util.Locale) null);
        }
    }

    private static final class M43 extends S5Loop {
        Object call() throws Exception {
            java.util.Collections.shuffle(new ArrayList<>());
            return null;
        }
    }

    private static final class M44 extends S5Loop {
        Object call() throws Exception {
            return java.time.LocalDate.now();
        }
    }

    private static final class M45 extends S5Loop {
        Object call() throws Exception {
            return java.time.chrono.JapaneseDate.now();
        }
    }

    private static final class M46 extends S5Loop {
        Object call() throws Exception {
            return java.time.chrono.IsoChronology.INSTANCE.dateNow();
        }
    }

    private static final class M47 extends S5Loop {
        Object call() throws Exception {
            return ((java.lang.reflect.Field) null).get(null);
        }
    }

    private static final class M48 extends S5Loop {
        Object call() throws Exception {
            return ((java.lang.reflect.Field) null).getInt(null);
        }
    }

    private static final class M49 extends S5Loop {
        Object call() throws Exception {
            return java.util.List.of().parallelStream();
        }
    }

    private static final class M50 extends S5Loop {
        Object call() throws Exception {
            return java.math.BigInteger.TEN.isProbablePrime(1);
        }
    }

    private static final class M51 extends S5Loop {
        Object call() throws Exception {
            return java.math.BigInteger.TEN.nextProbablePrime();
        }
    }

    private static final class M52 extends S5Loop {
        Object call() throws Exception {
            return java.math.BigInteger.probablePrime(8, null);
        }
    }

    private static final class M53 extends S5Loop {
        Object call() throws Exception {
            return java.util.stream.IntStream.of(1).parallel();
        }
    }
}
