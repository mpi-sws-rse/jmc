package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Transition functions that are not functions of their arguments: S5-TESTS.md 13 (ND1 to ND10). The answer is never a
 * PROVED that does not say that it assumes determinism.
 */
class S5NondeterminismTest {
    /** The machines here count their calls, which the scan refuses; tested is what the runs detect. */
    @BeforeEach
    void withoutTheScan() {
        S5Support.scan = false;
    }

    @AfterEach
    void withTheScan() {
        S5Support.scan = true;
    }

    private static final AtomicInteger COUNTER = new AtomicInteger();
    private static final Pattern PROVED = Pattern.compile("(?i)(?<!not )\\bproved(\\b|_)");
    private static final Pattern ASSUMPTION = Pattern.compile("(?i)assum.*determinis|determinis.*assum");

    /** Sources of numbers that JMC may not see. Those that the scan refuses are in S5ScanPrograms. */
    private static Map<String, IntSupplier> sources() {
        Map<String, IntSupplier> m = new LinkedHashMap<>();
        m.put("order of a HashSet", () -> {
            Object a = new Object();
            int n = 0;
            for (Object o : new HashSet<>(List.of(a, new Object(), new Object(), new Object(), new Object()))) {
                if (o == a) {
                    return n;
                }
                n++;
            }
            throw new IllegalStateException();
        });
        m.put("static counter", COUNTER::getAndIncrement);
        return m;
    }

    private static Cand loop(String name, Op op, Next next) {
        return cand(name, proc("P", st("p", c(0)), op, next)).templates(tmpl("a", st("p", X)));
    }

    /** No printed line says "proved" without the assumption. */
    private static void noPlain(String text) {
        for (String line : text.split("\\R")) {
            assertFalse(PROVED.matcher(line).find() && !ASSUMPTION.matcher(line).find(), "plain PROVED: " + line);
        }
    }

    private static Report checked(Report r) {
        noPlain(r.toString());
        noPlain(r.initial().toString());
        r.results().forEach(x -> noPlain(x.toString()));
        return r;
    }

    private static void requests(String where, Cand c, int k) {
        for (int i = 0; i < 3; i++) {
            Report r = checked(run(c, k));
            assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), where + ": " + r);
            r.results().forEach(x -> assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, x.answer(), where + ": " + r));
        }
    }

    private static void rates(String what, int runs, Cand c, int k) {
        Map<Answer, Integer> n = new TreeMap<>();
        for (int i = 0; i < runs; i++) {
            n.merge(checked(run(c, k)).answer(), 1, Integer::sum);
        }
        System.out.println("S5 RATE " + what + " K=" + k + " runs=" + runs + ": " + n.toString().replace(Answer.ASSUMPTION, "with the assumption"));
    }

    @Test
    void nd1_requestInNextOrOperation() {
        requests("next", loop("ND1 next", s -> COIN, (s, a) -> {
            new JmcRandom().nextInt();
            return s;
        }), 1);
        requests("operation", loop("ND1 operation", s -> {
            new JmcRandom().nextInt();
            return COIN;
        }, (s, a) -> s), 1);
        requests("only after option 1", loop("ND1 option", s -> COIN, (s, a) -> {
            if (eval(a.get(0).eq(1))) {
                new JmcRandom().nextInt();
            }
            return s;
        }), 1);
    }

    /** s0, s1, s2, s3 in a circle, K = 3; the request is made at s2: last step from s0, middle from s1, first from s2. */
    @Test
    void nd1_requestAtOneStep() {
        for (boolean inNext : new boolean[] {true, false}) {
            Cand c = cand("ND1 step " + inNext, proc("P", st("s0"), s -> {
                if (!inNext && s.control().equals("s2")) {
                    new JmcRandom().nextInt();
                }
                return COIN;
            }, (s, a) -> {
                if (inNext && s.control().equals("s2")) {
                    new JmcRandom().nextInt();
                }
                return st("s" + (s.control().charAt(1) - '0' + 1) % 4);
            })).templates(tmpl("t0", st("s0")), tmpl("t1", st("s1")), tmpl("t2", st("s2")), tmpl("t3", st("s3")));
            Report r = checked(run(c, 3));
            assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer());
            for (String t : List.of("t0", "t1", "t2")) {
                assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.result(t, 3).answer(), t + " in next " + inNext + ": " + r);
            }
        }
    }

    @Test
    void nd1_requestInOneProcessOfTwo() {
        for (boolean inNext : new boolean[] {true, false}) {
            Cand c = cand("ND1 two processes " + inNext, proc("P", st("p"), s -> COIN, (s, a) -> s),
                    proc("Q", st("q"), s -> {
                        if (!inNext) {
                            new JmcRandom().nextInt();
                        }
                        return COIN;
                    }, (s, a) -> {
                        if (inNext) {
                            new JmcRandom().nextInt();
                        }
                        return s;
                    })).templates(tmpl("a", st("p"), st("q")));
            Report r = checked(run(c, 1));
            assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
            assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.result("a", 0, 1).answer(), r.toString());
            System.out.println("S5 RATE budget 0, request in next=" + inNext + ": " + r.result("a", 1, 0).answer().name());
        }
    }

    @Test
    void nd2_nd3_requestUsedHeldOrSwallowed() {
        requests("used", loop("ND2", s -> COIN, (s, a) -> new JmcRandom().nextBoolean() ? s : st("bad")), 1);
        JmcRandom held = new JmcRandom(7);
        requests("held", loop("ND3 held", s -> COIN, (s, a) -> {
            held.nextInt();
            return s;
        }), 1);
        Next swallows = (s, a) -> {
            try {
                new JmcRandom().nextInt();
            } catch (Throwable t) {
                return s;
            }
            return s;
        };
        requests("swallowed in next", loop("ND3 swallowed", s -> COIN, swallows), 1);
        requests("swallowed in operation", loop("ND3 swallowed op", s -> {
            swallows.of(s, null);
            return COIN;
        }, (s, a) -> s), 1);
    }

    /** A request in {@code next} and {@code operation}, also swallowed: UNSUPPORTED, and the reason names it. */
    private static void unsupported(String what, Runnable request, String... names) {
        Runnable swallowed = () -> {
            try {
                request.run();
            } catch (Throwable t) {
                // goes on
            }
        };
        for (Runnable call : List.of(request, swallowed)) {
            for (boolean inNext : new boolean[] {true, false}) {
                String where = what + ", swallowed " + (call == swallowed) + ", in next " + inNext;
                Report r = checked(run(loop(where, s -> {
                    if (!inNext) {
                        call.run();
                    }
                    return COIN;
                }, (s, a) -> {
                    if (inNext) {
                        call.run();
                    }
                    return s;
                }), 1));
                assertEquals(Answer.UNSUPPORTED, r.answer(), where + ": " + r);
                assertTrue(Stream.of(names).anyMatch(r.toString()::contains), where + ": " + r);
            }
        }
    }

    @Test
    void nd11_randomNumberIsNamed() {
        unsupported("ND11", () -> new JmcRandom().nextInt(2), "RANDOM_VALUE");
    }

    @Test
    void nd12_assertionOfAFormula() {
        unsupported("ND12", () -> JmcAssert.check(new JmcBooleanFormula()), "SYMB_ASSERT_EVENT", "symbolic assertion");
        unsupported("ND12 text", () -> JmcAssert.check(new JmcBooleanFormula(), "s5"), "SYMB_ASSERT_EVENT",
                "symbolic assertion");
    }

    @Test
    void nd4_nd5_valueUnusedOrMatched() {
        sources().forEach((name, v) -> {
            rates("ND4 next, " + name, 20, loop("ND4", s -> COIN, (s, a) -> {
                v.getAsInt();
                return s;
            }), 1);
            rates("ND4 operation, " + name, 20, loop("ND4 op", s -> {
                v.getAsInt();
                return COIN;
            }, (s, a) -> s), 1);
            rates("ND5, " + name, 20, loop("ND5", s -> COIN, (s, a) -> st("p", c(v.getAsInt() & 1))), 1);
        });
    }

    /** The candidate is wrong: "bad" is in no template. */
    @Test
    void nd6_nd7_wrongCandidate() {
        sources().forEach((name, v) -> {
            rates("ND6 wrong 1/2, " + name, 40,
                    loop("ND6", s -> COIN, (s, a) -> (v.getAsInt() & 1) == 1 ? st("bad") : s), 1);
            rates("ND6 wrong 1/2 in operation, " + name, 40, loop("ND6 op", s -> (v.getAsInt() & 1) == 1
                    ? Operation.choose(val("j", c(0)), val("j", c(1))) : COIN,
                    (s, a) -> a.kind().equals("j") ? st("bad") : s), 1);
            rates("ND6 wrong 1/2, " + name, 40,
                    loop("ND6", s -> COIN, (s, a) -> (v.getAsInt() & 1) == 1 ? st("bad") : s), 3);
            if (!name.startsWith("order")) {
                rates("ND7 wrong 1/64, " + name, 40,
                        loop("ND7", s -> COIN, (s, a) -> (v.getAsInt() & 63) == 63 ? st("bad") : s), 1);
                rates("ND7 wrong 1/64, " + name, 40,
                        loop("ND7", s -> COIN, (s, a) -> (v.getAsInt() & 63) == 63 ? st("bad") : s), 3);
            }
        });
    }

    @Test
    void nd8_counterFromTheNthCall() {
        for (int n = 2; n <= 12; n++) {
            int from = n;
            AtomicInteger calls = new AtomicInteger();
            Report r = checked(run(loop("ND8 from call " + n, s -> COIN,
                    (s, a) -> calls.incrementAndGet() >= from ? st("bad") : s), 1));
            System.out.println("S5 RATE ND8 wrong from call " + n + ": " + r.answer().name() + ", calls " + calls.get());
        }
    }

    @Test
    void nd9_seededIsDeterministic() {
        rates("ND9 seeded", 3, loop("ND9", s -> COIN, (s, a) -> st("p", c(new Random(42).nextInt() & 1))), 1);
    }

    /** Every place that prints, for proofs of several sizes. */
    @Test
    void nd10_noPlainProved(@TempDir Path dir) throws IOException {
        int i = 0;
        for (Cand c : List.of(loop("ND10", s -> COIN, (s, a) -> s), requestReply(), token(), pair())) {
            for (int k = 1; k <= 3; k++) {
                Path out = dir.resolve("r" + i++);
                Report r = checked(run(c, k, o -> o.reportPath(out.toString())));
                if (c.name().equals("ND10")) {
                    assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
                    assertEquals(1 << k, r.executions());
                    assertTrue(ASSUMPTION.matcher(r.toString()).find(), r.toString());
                }
            }
        }
        int files = 0;
        try (Stream<Path> all = Files.walk(dir)) {
            for (Path p : all.filter(Files::isRegularFile).toList()) {
                files++;
                noPlain(Files.readString(p, StandardCharsets.ISO_8859_1));
            }
        }
        System.out.println("S5 RATE ND10 report files read: " + files);
    }
}
