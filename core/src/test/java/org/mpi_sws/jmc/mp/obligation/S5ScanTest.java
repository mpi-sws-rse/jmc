package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.S5ScanPrograms.Source;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

/** The scan of the classes of a state machine for random numbers and clocks: S5-TESTS.md 15 (SC1 to SC5). */
class S5ScanTest {

    private static Report run(StateMachine m, State start, int k) {
        SymInt x = SymInt.variable("x");
        Report r = new ObligationRunner(StateMachineProgram.builder().process("P", start, m).build(), k,
                List.of(Template.named("a").state("P", State.of("p", x)).build())).run();
        for (String line : r.toString().split("\\R")) {
            assertTrue(!line.contains("PROVED") || line.contains("assuming"), "plain PROVED: " + line);
        }
        return r;
    }

    static Report run(StateMachine m, int k) {
        return run(m, State.of("p", SymInt.of(0)), k);
    }

    /** Refused before any run, and the call is named. */
    private static void refused(String what, StateMachine m, State start, int k, int runs, String text) {
        for (int i = 0; i < runs; i++) {
            Report r = run(m, start, k);
            assertEquals(Answer.UNSUPPORTED, r.answer(), what + ": " + r);
            assertEquals(0, r.programs(), what + ": " + r);
            assertEquals(0, r.executions(), what + ": " + r);
            r.results().forEach(x -> assertEquals(Answer.UNSUPPORTED, x.answer(), what));
            assertTrue(r.toString().contains(text), what + " is not named: " + r);
        }
    }

    private static void refused(String what, StateMachine m, String text) {
        refused(what, m, State.of("p", SymInt.of(0)), 1, 3, text);
    }

    private static void eachSource(boolean inTheOrder) {
        for (Map.Entry<String, Source> e : S5ScanPrograms.sources().entrySet()) {
            Source s = e.getValue();
            if (s.inTheOrder() != inTheOrder) {
                continue;
            }
            for (String use : List.of("unused", "matched", "wrong", "operation", "rare")) {
                for (int k : new int[] {1, 3}) {
                    refused(e.getKey() + " " + use + " K=" + k, s.machine().apply(use), State.of("p", SymInt.of(0)), k,
                            40, s.text());
                }
            }
            System.out.println("S5 RATE SC1 " + e.getKey() + ": refused in all runs, 40 for each use and bound");
        }
    }

    @Test
    void sc1_sourcesOfTheOrder() {
        eachSource(true);
    }

    @Test
    void sc1_otherSources() {
        eachSource(false);
    }

    @Test
    void sc2_inTheCodeOfTheMachine() {
        refused("next", new S5ScanPrograms.InNext(), "nanoTime");
        refused("operation", new S5ScanPrograms.InOperation(), "Random");
        refused("lambda", new S5ScanPrograms.InLambda(), "Random");
        refused("static initialiser", new S5ScanPrograms.InStaticInitialiser(), "nanoTime");
        refused("beside a condition", new S5ScanPrograms.BesideACondition(), "Random");
        refused("dead code", new S5ScanPrograms.InDeadCode(), "nanoTime");
        refused("reference to a method", new S5ScanPrograms.ByReferenceToClock(), "nanoTime");
        refused("reference to a constructor", new S5ScanPrograms.ByReferenceToConstructor(), "Random");
    }

    @Test
    void sc2_inOtherClasses() {
        refused("anonymous class", new S5ScanPrograms.InAnonymous(), "nanoTime");
        refused("nested class", new S5ScanPrograms.InNested(), "Random");
        refused("helper", new S5ScanPrograms.InHelper(), "nanoTime");
        refused("helper of a helper", new S5ScanPrograms.InHelperOfHelper(), "nanoTime");
        refused("superclass", new S5ScanPrograms.InSuperclass(), "Random");
        refused("default method", new S5ScanPrograms.InDefaultMethod(), "nanoTime");
        refused("record", new S5ScanPrograms.InRecord(), "nanoTime");
        refused("body of an enum constant", new S5ScanPrograms.InEnumBody(), "Random");
    }

    @Test
    void sc2_inObjectsOfTheMachine() {
        refused("lambda of another class", new S5ScanPrograms.HoldsFunction(S5ScanPrograms.Functions.nano()),
                "nanoTime");
        refused("reference of another class", new S5ScanPrograms.HoldsReference(S5ScanPrograms.References.nano()),
                "nanoTime");
        refused("object", new S5ScanPrograms.HoldsObject(new S5ScanPrograms.NanoNumbers()), "nanoTime");
        refused("list", new S5ScanPrograms.HoldsList(List.of(new S5ScanPrograms.NanoNumbers())), "nanoTime");
        refused("array", new S5ScanPrograms.HoldsArray(new S5ScanPrograms.NanoNumbers()), "nanoTime");
        refused("captured", new S5ScanPrograms.HoldsFunction(
                S5ScanPrograms.Captures.of(new S5ScanPrograms.NanoNumbers())), "nanoTime");
    }

    @Test
    void sc2_startState() {
        refused("start of the machine's class", new S5ScanPrograms.OwnStart(), S5ScanPrograms.OwnStart.start(), 1, 3,
                "nanoTime");
    }

    /** A fixed value for the run, whatever made it: a proof for it is right, if the report shows the value. */
    @Test
    void sc2_startAndTemplateOfAnotherClass() {
        for (int i = 0; i < 5; i++) {
            State start = S5ScanPrograms.Starts.start();
            Report r = run(new S5ScanPrograms.Clean(), start, 1);
            System.out.println("S5 RATE SC2 start state made by another class: " + r.answer().name());
            assertTrue(r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS || r.answer() == Answer.UNSUPPORTED, r.toString());
            assertTrue(r.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS || r.toString().contains(start.toString()),
                    start + " is not in the report: " + r);
        }
        // The value stands in the template: the start is in it, and x is that value.
        for (int i = 0; i < 5; i++) {
            State start = S5ScanPrograms.Starts.start();
            SymInt x = SymInt.variable("x");
            Report r = new ObligationRunner(StateMachineProgram.builder().process("P", start,
                    new S5ScanPrograms.Clean()).build(), 1, List.of(Template.named("a").state("P", State.of("p", x))
                    .where(x.eq(start.get(0))).build())).run();
            assertTrue(r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS || r.answer() == Answer.UNSUPPORTED, r.toString());
            String constraint = x.eq(start.get(0)).toString();
            assertTrue(r.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS || r.toString().contains(start.toString())
                    || r.toString().contains(constraint), constraint + " is not in the report: " + r);
        }
    }

    /** The file has the right class name, but not the code that runs: refused, or the sentence says so. */
    @Test
    void al0_otherVersionOfTheClass() throws Exception {
        byte[] real = bytes(S5ScanPrograms.Disguised.class);
        byte[] shown = new String(real, java.nio.charset.StandardCharsets.ISO_8859_1).replace("nanoTime", "myNumber")
                .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        class Lying extends ClassLoader {
            Lying() {
                super(S5ScanTest.class.getClassLoader());
            }

            Class<?> define(byte[] b) {
                return defineClass(null, b, 0, b.length);
            }

            @Override
            public InputStream getResourceAsStream(String name) {
                return new java.io.ByteArrayInputStream(shown);
            }
        }

        for (int i = 0; i < 40; i++) {
            Report r = run((StateMachine) new Lying().define(real).getConstructor().newInstance(), 1);
            if (i == 0) {
                System.out.println("S5 TEXT AL0 other version of the class: " + r);
            }
            assertTrue(r.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS || Answer.ASSUMPTION.contains("class file"), r.toString());
        }
    }

    /** Another method of the class that contains the lambdas reads a clock; nothing calls it. */
    @Test
    void sc7_lambdasBesideAClock() {
        Report r = run(S5ScanPrograms.LambdasBesideAClock.machine(), 1);
        System.out.println("S5 TEXT SC7 " + r);
        assertTrue(r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS || r.answer() == Answer.UNSUPPORTED && r.executions() == 0, r.toString());
    }

    private static void wrong(String what, StateMachine m) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            n.merge(run(m, 1).answer().name(), 1, Integer::sum);
        }
        System.out.println("S5 RATE SC8 " + what + " runs=40: " + n);
        assertEquals(Map.of("UNSUPPORTED", 40), n, what);
    }

    @Test
    void sc8_inheritedStaticMethod() {
        wrong("GregorianCalendar.getInstance", new S5ScanPrograms.InheritedStatic());
    }

    @Test
    void sc8_inheritedByAClassOfTheUser() {
        wrong("getInstance through a user class", new S5ScanPrograms.InheritedByOwnClass());
    }

    @Test
    void sc8_atomicReference() {
        wrong("AtomicReference", new S5ScanPrograms.HoldsReferenceTo(new S5ScanPrograms.FastNumbers()));
    }

    @Test
    void sc8_atomicReferenceArray() {
        wrong("AtomicReferenceArray", new S5ScanPrograms.HoldsReferenceArray(new S5ScanPrograms.FastNumbers()));
    }

    @Test
    void sc8_stampedReference() {
        wrong("AtomicStampedReference", new S5ScanPrograms.HoldsStamped(new S5ScanPrograms.FastNumbers()));
    }

    @Test
    void sc8_markableReference() {
        wrong("AtomicMarkableReference", new S5ScanPrograms.HoldsMarkable(new S5ScanPrograms.FastNumbers()));
    }

    @Test
    void sc8_accumulator() {
        wrong("LongAccumulator", new S5ScanPrograms.HoldsAccumulator(S5ScanPrograms.Makers.accumulator()));
    }

    @Test
    void sc8_comparatorOfAQueue() {
        wrong("PriorityBlockingQueue", new S5ScanPrograms.HoldsQueue(S5ScanPrograms.Makers.queue()));
    }

    @Test
    void sc8_classFileOfAnotherClass() throws Exception {
        byte[] clean = bytes(S5ScanPrograms.Clean.class);
        class Lying extends ClassLoader {
            Lying() {
                super(S5ScanTest.class.getClassLoader());
            }

            Class<?> define(byte[] b) {
                return defineClass(null, b, 0, b.length);
            }

            @Override
            public InputStream getResourceAsStream(String name) {
                return new java.io.ByteArrayInputStream(clean);
            }
        }

        wrong("class file of another class", (StateMachine) new Lying().define(bytes(S5ScanPrograms.Disguised.class))
                .getConstructor().newInstance());
    }

    /** Refused, or the sentence of PROVED names the hiding place. */
    @Test
    void sc3_hiddenCallsAreNamed() {
        AtomicInteger written = new AtomicInteger();
        Thread older = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                written.set((int) System.nanoTime() & 0xfffff);
            }
        });
        older.setDaemon(true);
        older.start();
        Map<String, StateMachine> hidden = new LinkedHashMap<>();
        hidden.put("(?i)reflecti", new S5ScanPrograms.ByReflection());
        hidden.put("(?i)reflecti|method handle", new S5ScanPrograms.ByMethodHandle());
        hidden.put("(?i)librar", new S5ScanPrograms.ByShuffle());
        hidden.put("(?i)librar|identit|hash", new S5ScanPrograms.ByHashOrder());
        hidden.put("(?i)identit|hash", new S5ScanPrograms.ByObjectHash());
        hidden.put("(?i)older thread", new S5ScanPrograms.ByOlderThread(written));
        hidden.put("(?i)field|object that .*chang|array", new S5ScanPrograms.ByOwnArray());
        hidden.put("(?i)field|object that .*chang", new S5ScanPrograms.ByStaticCounter());
        StringBuilder unnamed = new StringBuilder();
        hidden.forEach((name, m) -> {
            Map<String, Integer> n = new TreeMap<>();
            for (int i = 0; i < 40; i++) {
                n.merge(run(m, 1).answer().name(), 1, Integer::sum);
            }
            String what = m.getClass().getSimpleName();
            System.out.println("S5 RATE SC3 " + what + " runs=40: " + n);
            if (n.containsKey("PROVED_UNDER_THE_ASSUMPTIONS") && !java.util.regex.Pattern.compile(name).matcher(Answer.ASSUMPTION).find()) {
                unnamed.append(what).append(' ');
            }
        });
        older.interrupt();
        assertEquals("", unnamed.toString(), "neither refused nor named in: " + Answer.ASSUMPTION);
    }

    @Test
    void sc4_noFalseRefusal() {
        for (StateMachine m : List.of(new S5ScanPrograms.Clean(),
                new S5ScanPrograms.NameInText(), new S5ScanPrograms.OwnNames())) {
            for (int k = 1; k <= 3; k++) {
                Report r = run(m, k);
                assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), m.getClass().getSimpleName() + ": " + r);
                assertEquals(1 << k, r.executions());
            }
        }
    }

    private static byte[] bytes(Class<?> c) throws IOException {
        try (InputStream in = c.getResourceAsStream(c.getName().substring(c.getName().lastIndexOf('.') + 1) + ".class")) {
            return in.readAllBytes();
        }
    }

    /** Defines the clean machine itself and gives nobody its bytes. */
    private static final class Silent extends ClassLoader {
        Silent() {
            super(S5ScanTest.class.getClassLoader());
        }

        Class<?> define(byte[] b) {
            return defineClass(null, b, 0, b.length);
        }

        @Override
        public URL getResource(String name) {
            return null;
        }

        @Override
        public Enumeration<URL> getResources(String name) {
            return Collections.emptyEnumeration();
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            return null;
        }
    }

    @Test
    void sc5_unreadableClasses() throws Exception {
        byte[] clean = bytes(S5ScanPrograms.Clean.class);
        Map<String, StateMachine> machines = new LinkedHashMap<>();
        machines.put("hidden class", (StateMachine) MethodHandles.lookup().defineHiddenClass(clean, true).lookupClass()
                .getConstructor().newInstance());
        machines.put("class of another loader",
                (StateMachine) new Silent().define(clean).getConstructor().newInstance());
        S5Loop inner = new S5ScanPrograms.Clean();
        machines.put("proxy", (StateMachine) Proxy.newProxyInstance(S5ScanTest.class.getClassLoader(),
                new Class<?>[] {StateMachine.class}, (p, method, a) -> method.invoke(inner, a)));
        machines.forEach((what, m) -> {
            Report r = run(m, 1);
            System.out.println("S5 RATE SC5 " + what + ": " + r.answer().name() + ", executions " + r.executions());
            assertEquals(Answer.UNSUPPORTED, r.answer(), what + ": " + r);
            assertEquals(0, r.executions(), what + ": " + r);
        });
    }

    /** Every item that the order wants in the sentence. */
    @Test
    void sc3_sentence() {
        for (String item : List.of("JMC's own code", "state in a field", "array in a final field", "static field",
                "older thread", "class loader", "a different state")) {
            assertTrue(Answer.ASSUMPTION.contains(item), item + " is not in: " + Answer.ASSUMPTION);
        }
        assertNotEquals("", Answer.ASSUMPTION);
    }
}
