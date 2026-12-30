package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The oracle itself, before it is used against the tool: against numbers by hand, against the statements of T0.md, and
 * against {@link C5Oracle}. No code of {@code must} runs.
 *
 * <p>Tested, not assumed, for programs that satisfy O-D by construction, against {@link C6Machine#reach}, which searches
 * the original program without a bound:
 * <ul>
 *   <li>T0 (1): no process has more than N events, with N the number of values of alpha;
 *   <li>T0 (2): the values of alpha are those of the original program, and for each value the smallest execution that
 *       has it is as large as the smallest one <em>without a cutoff</em>. This is the theorem: a smallest execution with
 *       the value of G is not larger than G;
 *   <li>T0 (3) for failures: the same kinds, found as events of P^c and never only behind a cutoff;
 *   <li>Corollaries 6.1 and 6.2;
 *   <li>Definition 2.1, computed again from the texts of the executions alone. This is what sees too few cutoffs: the
 *       statements above hold also for an oracle that leaves out witnesses ({@link #tooFewCutoffsAreNoticed}).
 * </ul>
 * All for the projection without the events {@code err} and {@code blk}, see {@link C6Oracle}. Not tested: programs for
 * which a search gives up, and for an infinite N more than {@link #unboundedProgramsUpToASize}.
 */
@Timeout(value = 1200, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C6OracleTest {

    private static final int NO_BUDGET = Integer.MAX_VALUE;
    private static final List<CommunicationModel> MODELS = List.of(CommunicationModel.ASYN, CommunicationModel.P2P);

    @Test
    void numbersByHand() {
        List<String> wrong = new ArrayList<>();
        C6Programs.HAND.forEach((name, hand) -> {
            boolean raw = name.startsWith("raw/");
            String program = raw ? name.substring(4) : name;
            for (CommunicationModel m : MODELS) {
                if (hand.counts(m) == null) {
                    continue;
                }
                C5Program p = C6Programs.MACHINES.containsKey(program) ? C6Programs.MACHINES.get(program).program(m)
                        : C6Programs.HIDDEN.get(program).apply(m);
                C6Oracle.Result o = C6Oracle.explore(p, raw ? C6Oracle.Mode.RAW : C6Oracle.Mode.DECLARED, NO_BUDGET,
                        300_000);
                if (o.overflow() && name.equals("raw/reply3")) {
                    System.out.println("C6 not compared, the oracle gave up: " + name + " " + m + ": "
                            + o.gaveUp());
                    continue;
                }
                if (o.overflow() || !o.kinds().isEmpty() || o.inconsistent() || !o.counts().equals(hand.counts(m))
                        || !hand.sizes().isEmpty() && !o.sizes().equals(hand.sizes())) {
                    wrong.add(name + " " + m + ": " + o.counts() + " " + o.sizes() + ", by hand " + hand);
                }
            }
        });
        assertEquals(List.of(), wrong);
    }

    /** 4.3: which blocked executions are deadlocks. The parts add up, and by hand they are as in {@code ENDS}. */
    @Test
    void kindsOfEndsByHand() {
        for (String name : C6Programs.ENDS) {
            for (CommunicationModel m : MODELS) {
                C6Oracle.Result o = C6Oracle.explore(C6Programs.MACHINES.get(name).program(m),
                        C6Oracle.Mode.DECLARED, NO_BUDGET, 10_000);
                assertFalse(o.overflow(), name + " " + m + ": " + o.gaveUp());
                String stuck = C6Oracle.stuck(o.terminals());
                assertEquals(C6Programs.HAND.get(name).stuck(), stuck, name + " " + m);
                String[] parts = stuck.split("/");
                assertEquals(o.blocked(), Integer.parseInt(parts[0]) + Integer.parseInt(parts[1]), name + " " + m);
            }
        }
    }

    /**
     * The comparison of one program with T0.
     *
     * @param wrong the differences
     * @param gaveUp the search that gave up, and why; or null. Then nothing was compared.
     * @param executions the number of executions of P^c, complete or not
     * @param n the number of values of alpha
     * @param reach what the original program can do; or null
     */
    private record Compared(List<String> wrong, String gaveUp, int executions, int n, C6Machine.Reach reach) {
        static Compared not(String why) {
            return new Compared(List.of(), why, 0, 0, null);
        }

        boolean fails() {
            return !reach.kinds().isEmpty();
        }
    }

    /** What is kept of an execution of P^c: the number of its value, and which last events are cutoffs. */
    private record Kept(int value, List<Boolean> repeats) {}

    /** All executions of P^c that an exploration visits. */
    private static final class Executions implements C6Oracle.Visitor {
        private final C6Machine machine;
        private final C6Oracle.Mode mode;
        /** The vectors of states and pending messages. */
        final Set<String> states = new HashSet<>();
        /** The values of alpha, numbered. */
        final Map<String, Integer> values = new HashMap<>();
        /** For each value the size of its smallest execution without a cutoff. */
        final Map<String, Integer> smallest = new HashMap<>();
        final Map<String, Kept> all = new HashMap<>();
        /** The largest number of events of one process. */
        int longest;
        final List<String> wrong = new ArrayList<>();

        Executions(C6Machine machine, C6Oracle.Mode mode) {
            this.machine = machine;
            this.mode = mode;
        }

        @Override
        public void visit(C6Oracle.Visit v) {
            states.add(machine.value(v.got(), v.pending()));
            String value = v.keys() + " " + v.pending();
            // The machine computes the keys forwards, the oracle backwards from the last event.
            if (!value.equals(machine.value(mode, v.got(), v.pending())) && wrong.size() < SHOWN) {
                wrong.add("the key of " + v.text() + " is " + value + ", by the automaton "
                        + machine.value(mode, v.got(), v.pending()));
            }
            values.putIfAbsent(value, values.size());
            // A cutoff has no successor in its process, so one that is not the last event is impossible.
            if (!v.repeats().contains(true)) {
                smallest.merge(value, v.size(), Math::min);
            }
            all.put(v.text(), new Kept(values.get(value), v.repeats()));
            v.got().forEach(own -> longest = Math.max(longest, own.size()));
        }
    }

    /** How many examples of one difference are shown. */
    private static final int SHOWN = 5;

    private static List<String> some(Set<String> all, Set<String> without) {
        return all.stream().filter(x -> !without.contains(x)).limit(SHOWN).toList();
    }

    /** T0 (2) with the witnesses; {@code sizes} are the values of the original program with their smallest sizes. */
    private static List<String> smallestWithoutCutoff(Map<String, Integer> sizes, Executions e) {
        List<String> wrong = new ArrayList<>();
        if (!e.values.keySet().equals(sizes.keySet())) {
            wrong.add("T0 (2), alpha: lost " + some(sizes.keySet(), e.values.keySet()) + ", not reachable "
                    + some(e.values.keySet(), sizes.keySet()));
        }
        List<String> larger = sizes.entrySet().stream().filter(x -> !x.getValue().equals(e.smallest.get(x.getKey())))
                .limit(SHOWN).map(x -> x + " events, without a cutoff " + e.smallest.get(x.getKey())).toList();
        if (!larger.isEmpty()) {
            wrong.add("T0 (2), the witness: " + larger);
        }
        return wrong;
    }

    /**
     * Definition 2.1 from the texts: [e] is again an execution of P^c (Lemma 2.4 (a)), so it has a text and a value; e
     * is a cutoff iff an event of [e] other than e, or the empty execution, has the value of [e]. By Lemma 2.2 this
     * does not depend on the execution that has e. Everything before e is computed here from the texts, not by the oracle.
     */
    private static List<String> definition(Map<String, Kept> all) {
        List<String> wrong = new ArrayList<>();
        Map<String, Boolean> cutoffs = new HashMap<>();
        for (Map.Entry<String, Kept> x : all.entrySet()) {
            if (wrong.size() >= SHOWN) {
                break;
            }
            List<List<String>> events = Arrays.stream(x.getKey().split("\\|", -1))
                    .map(t -> t.isEmpty() ? List.<String>of() : List.of(t.split(" "))).toList();
            for (int p = 0; p < events.size(); p++) {
                boolean cutoff = false;
                if (!events.get(p).isEmpty()) {
                    int[] past = past(events, p, events.get(p).size());
                    String prefix = text(events, past);
                    Boolean known = cutoffs.get(p + " " + prefix);
                    if (known == null) {
                        known = repeats(all, events, p, past);
                        cutoffs.put(p + " " + prefix, known);
                    }
                    cutoff = known;
                }
                if (cutoff != x.getValue().repeats().get(p)) {
                    wrong.add("Definition 2.1: the last event of " + p + " in " + x.getKey() + " is "
                            + (cutoff ? "a cutoff" : "no cutoff") + ", not so by the oracle");
                }
            }
        }
        return wrong;
    }

    private static boolean repeats(Map<String, Kept> all, List<List<String>> events, int p, int[] past) {
        int value = all.get(text(events, past)).value();
        if (all.get(text(events, new int[past.length])).value() == value) {
            return true;
        }
        for (int q = 0; q < past.length; q++) {
            for (int count = 1; count <= past[q]; count++) {
                if ((q != p || count < past[p]) && all.get(text(events, past(events, q, count))).value() == value) {
                    return true;
                }
            }
        }
        return false;
    }

    /** How many events each process has in [e], for the event {@code count - 1} of {@code process}. */
    private static int[] past(List<List<String>> events, int process, int count) {
        int[] past = new int[events.size()];
        Deque<int[]> open = new ArrayDeque<>();
        open.push(new int[] {process, count});
        while (!open.isEmpty()) {
            int[] next = open.pop();
            int q = next[0];
            for (int i = past[q]; i < next[1]; i++) {
                String event = events.get(q).get(i);
                int hash = event.indexOf('#');
                // R<sender>#<number of the send>, also with T; a send begins with S and a choice with N.
                if (hash > 0 && (event.charAt(0) == 'R' || event.charAt(0) == 'T')) {
                    int sender = Integer.parseInt(event.substring(1, hash));
                    open.push(new int[] {sender, position(events.get(sender),
                            Integer.parseInt(event.substring(hash + 1))) + 1});
                }
            }
            past[q] = Math.max(past[q], next[1]);
        }
        return past;
    }

    /** The position of the send with this number. */
    private static int position(List<String> events, int number) {
        int left = number;
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).charAt(0) == 'S' && left-- == 0) {
                return i;
            }
        }
        throw new IllegalStateException("no send " + number + " in " + events);
    }

    private static String text(List<List<String>> events, int[] counts) {
        List<List<String>> prefix = new ArrayList<>();
        for (int p = 0; p < counts.length; p++) {
            prefix.add(events.get(p).subList(0, counts[p]));
        }
        return C5Program.join(prefix);
    }

    private static Compared theory(C6Machine machine, CommunicationModel m, C6Oracle.Mode mode, C6Oracle.Bound bound,
                                   int vectors, int pendingMessages, long work) {
        C6Machine.Reach reach = machine.reach(m, vectors, pendingMessages, work);
        if (!reach.finite()) {
            return Compared.not("state search: " + reach.gaveUp());
        }
        Executions e = new Executions(machine, mode);
        C6Oracle.Result o = C6Oracle.explore(machine.program(m), mode, NO_BUDGET, bound, e);
        if (o.overflow()) {
            return Compared.not("P^c: " + o.gaveUp());
        }
        List<String> wrong = new ArrayList<>();
        String where = machine.name() + " " + m + " " + mode + ": ";
        e.wrong.forEach(w -> wrong.add(where + w));
        if (!e.states.equals(reach.values())) {
            wrong.add(where + "T0 (2), states and pending messages: lost " + some(reach.values(), e.states)
                    + ", not reachable " + some(e.states, reach.values()));
        }
        // If T0 (2) holds, the original program has no more values than P^c; so the search has this limit only.
        C6Machine.Reach ranges = machine.reach(m, mode, e.values.size(), Integer.MAX_VALUE, Long.MAX_VALUE,
                Integer.MAX_VALUE);
        if (!ranges.finite()) {
            wrong.add(where + "T0 (2), alpha: P^c has " + e.values.size() + " values, the original program "
                    + ranges.gaveUp());
        } else {
            smallestWithoutCutoff(ranges.sizes(), e).forEach(w -> wrong.add(where + w));
            if (e.longest > ranges.values().size()) {
                wrong.add(where + "T0 (1): a process with " + e.longest + " events, N = " + ranges.values().size());
            }
        }
        definition(e.all).forEach(w -> wrong.add(where + w));
        // O-D holds: no failure, and no other end, is behind a cutoff. So kinds and eventKinds must be the same.
        if (!o.behindCutoffs().isEmpty()) {
            wrong.add(where + "ends behind a cutoff, although O-D holds: "
                    + o.behindCutoffs().stream().limit(SHOWN).toList());
        }
        if (!o.eventKinds().equals(reach.kinds()) || !o.kinds().equals(reach.kinds())) {
            wrong.add(where + "T0 (3): failures " + o.eventKinds() + ", with those behind a cutoff " + o.kinds()
                    + ", in the original program " + reach.kinds());
        }
        if (o.inconsistent()) {
            wrong.add(where + "a wrong declaration, although O-D holds");
        }
        // For both corollaries a process that has failed is a finished one, and the others go on; so they are compared
        // also for programs that fail. 6.1 speaks of a thread stuck at a receive, also beside a failed assume. By the
        // same argument whether only failed assumes hold an execution is a function of its value too.
        String stuck = C6Oracle.stuck(o.terminals());
        if (reach.deadlock() == stuck.startsWith("0/")) {
            wrong.add(where + "6.1: a deadlock " + reach.deadlock() + ", receive/assume " + stuck);
        }
        if (reach.assumeOnly() == stuck.endsWith("/0")) {
            wrong.add(where + "an end by assumes only " + reach.assumeOnly() + ", receive/assume " + stuck);
        }
        if (reach.infinite() != o.cutoffs()) {
            wrong.add(where + "6.2: an infinite execution " + reach.infinite() + ", a cutoff " + o.cutoffs());
        }
        return new Compared(wrong, null, o.status().size(), e.values.size(), reach);
    }

    /** Prints a line, and appends it to a file, which is there also if this JVM is killed. */
    private static void log(String file, String line) {
        System.out.println("C6 theory " + line);
        System.out.flush();
        try {
            Path path = Path.of("build", "test-results", "c6", "theory-" + file + ".log");
            Files.createDirectories(path.getParent());
            Files.writeString(path, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String text(Compared c) {
        return c.gaveUp() != null ? "GAVE UP, not compared: " + c.gaveUp()
                : (c.wrong().isEmpty() ? "agrees, " : "DIFFERS, ") + c.executions() + " executions, N = " + c.n()
                        + ", infinite " + c.reach().infinite() + ", deadlock " + c.reach().deadlock()
                        + ", by assumes " + c.reach().assumeOnly() + ", failures " + c.reach().kinds();
    }

    private static void theoryOn(Iterable<String> names, CommunicationModel m, C6Oracle.Mode mode,
                                 Set<String> mayGiveUp) {
        List<String> wrong = new ArrayList<>();
        String file = "machines-" + m + "-" + mode;
        for (String name : names) {
            log(file, name + " begins");
            Compared c = theory(C6Programs.MACHINES.get(name), m, mode,
                    new C6Oracle.Bound(150_000, 10_000_000, Integer.MAX_VALUE), 100_000, 16, 20_000_000);
            log(file, name + " " + text(c));
            wrong.addAll(c.wrong());
            if (c.gaveUp() != null && !mayGiveUp.contains(name)) {
                wrong.add(name + " was not compared: " + c.gaveUp());
            }
        }
        assertEquals(List.of(), wrong);
    }

    private static List<String> machines() {
        return C6Programs.MACHINES.keySet().stream().filter(x -> !C6Programs.UNBOUNDED.contains(x)).toList();
    }

    @Test
    void theoryOnTheMachinesAsyn() {
        // N is infinite for bad-lock: see there.
        theoryOn(machines(), CommunicationModel.ASYN, C6Oracle.Mode.DECLARED, Set.of("bad-lock"));
    }

    @Test
    void theoryOnTheMachinesP2p() {
        // Finite, but with many executions.
        theoryOn(machines(), CommunicationModel.P2P, C6Oracle.Mode.DECLARED, Set.of("bad-lock"));
    }

    private static final List<String> RAW = List.of("reply1", "reply2", "assume", "reply-and-waiting", "ping", "ring3",
            "mutex2", "lasso", "assume-declared", "revisit-uncuts", "revisit-cuts", "revisit-moves-witness",
            "cutoff-send-is-read", "bad-tick", "bad-checked-choice", "bad-in-the-key", "assume-in-the-key");

    @Test
    void theoryWithTheRawKeyAsyn() {
        theoryOn(RAW, CommunicationModel.ASYN, C6Oracle.Mode.RAW, Set.of());
    }

    @Test
    void theoryWithTheRawKeyP2p() {
        theoryOn(RAW, CommunicationModel.P2P, C6Oracle.Mode.RAW, Set.of());
    }

    // ---------------------------------------------------------------- random programs

    /** What each part must compare; three parts for each model and key. */
    private static final int COMPARED = 100;
    /** Of these, programs with an infinite execution and no failure: there Corollary 6.2 asks for a cutoff. */
    private static final int INFINITE = 20;
    /**
     * Of the compared ones, programs with a reachable deadlock, with a failure, and with a deadlock beside an infinite
     * execution: without them T0 (3) and Corollary 6.1 would only compare "none" with "none". These numbers are guesses
     * until the first run: about a third of the actions are blocking receives; one of 25 is a failure, for every second
     * seed. The part goes on until it has them, up to the limits below.
     */
    private static final int DEADLOCKS = 20;
    private static final int FAILING = 5;
    private static final int DEADLOCKS_AND_CUTS = 5;
    /** Smaller programs are compared, but not counted. */
    private static final int LEAST_EXECUTIONS = 5;
    private static final int SEEDS = 20_000;
    /** No program is begun later; the part then fails for its numbers, and is not killed. */
    private static final long MILLIS = 400_000;
    private static final C6Oracle.Bound SMALL = new C6Oracle.Bound(3_000, 60_000, 24);

    /**
     * Takes the seeds in order until enough programs were compared. A program for which one of the searches gives up is
     * no evidence: it is counted apart, and never among the compared ones.
     */
    private static void theoryOnRandom(CommunicationModel m, C6Oracle.Mode mode, int part) {
        String file = "random-" + m + "-" + mode + "-" + part;
        long start = System.nanoTime();
        List<String> wrong = new ArrayList<>();
        Map<String, Integer> gaveUp = new TreeMap<>();
        int seeds = 0;
        int compared = 0;
        int small = 0;
        int infinite = 0;
        int deadlocks = 0;
        int failing = 0;
        int both = 0;
        int assumes = 0;
        while ((compared < COMPARED || infinite < INFINITE || deadlocks < DEADLOCKS || failing < FAILING
                || both < DEADLOCKS_AND_CUTS) && seeds < SEEDS && wrong.size() < 5
                && (System.nanoTime() - start) / 1_000_000 < MILLIS) {
            long seed = 1_000_000L * part + seeds++;
            boolean failures = seed % 2 == 0;
            String program = C6Programs.randomText(seed, failures);
            log(file, "seed " + seed + " " + program);
            Compared c = theory(C6Programs.random(seed, failures), m, mode, SMALL, 3_000, 12, 500_000);
            log(file, "seed " + seed + " " + text(c));
            c.wrong().forEach(w -> wrong.add(w + " in " + program));
            if (c.gaveUp() != null) {
                gaveUp.merge(c.gaveUp(), 1, Integer::sum);
            } else if (c.executions() < LEAST_EXECUTIONS) {
                small++;
            } else {
                compared++;
                infinite += !c.fails() && c.reach().infinite() ? 1 : 0;
                deadlocks += c.reach().deadlock() ? 1 : 0;
                failing += c.fails() ? 1 : 0;
                both += c.reach().deadlock() && c.reach().infinite() ? 1 : 0;
                assumes += c.reach().assumeOnly() ? 1 : 0;
            }
        }
        String numbers = seeds + " seeds: " + compared + " compared, of these " + infinite
                + " infinite without a failure, " + deadlocks + " with a deadlock, " + both
                + " with a deadlock and an infinite execution, " + failing + " with a failure, " + assumes
                + " with an end by assumes only; " + small + " compared but small; not compared " + gaveUp + "; "
                + (System.nanoTime() - start) / 1_000_000 + " ms";
        log(file, "TOTAL " + numbers);
        assertEquals(List.of(), wrong);
        assertTrue(compared >= COMPARED && infinite >= INFINITE, "too few programs were compared: " + numbers);
        assertTrue(deadlocks >= DEADLOCKS && both >= DEADLOCKS_AND_CUTS, "6.1 is nearly vacuous: " + numbers);
        assertTrue(failing >= FAILING, "T0 (3) is nearly vacuous: " + numbers);
    }

    @Test
    void theoryOnRandomAsyn1() {
        theoryOnRandom(CommunicationModel.ASYN, C6Oracle.Mode.DECLARED, 1);
    }

    @Test
    void theoryOnRandomAsyn2() {
        theoryOnRandom(CommunicationModel.ASYN, C6Oracle.Mode.DECLARED, 2);
    }

    @Test
    void theoryOnRandomAsyn3() {
        theoryOnRandom(CommunicationModel.ASYN, C6Oracle.Mode.DECLARED, 3);
    }

    @Test
    void theoryOnRandomP2p1() {
        theoryOnRandom(CommunicationModel.P2P, C6Oracle.Mode.DECLARED, 1);
    }

    @Test
    void theoryOnRandomP2p2() {
        theoryOnRandom(CommunicationModel.P2P, C6Oracle.Mode.DECLARED, 2);
    }

    @Test
    void theoryOnRandomP2p3() {
        theoryOnRandom(CommunicationModel.P2P, C6Oracle.Mode.DECLARED, 3);
    }

    @Test
    void theoryOnRandomRawAsyn1() {
        theoryOnRandom(CommunicationModel.ASYN, C6Oracle.Mode.RAW, 1);
    }

    @Test
    void theoryOnRandomRawAsyn2() {
        theoryOnRandom(CommunicationModel.ASYN, C6Oracle.Mode.RAW, 2);
    }

    @Test
    void theoryOnRandomRawAsyn3() {
        theoryOnRandom(CommunicationModel.ASYN, C6Oracle.Mode.RAW, 3);
    }

    @Test
    void theoryOnRandomRawP2p1() {
        theoryOnRandom(CommunicationModel.P2P, C6Oracle.Mode.RAW, 1);
    }

    @Test
    void theoryOnRandomRawP2p2() {
        theoryOnRandom(CommunicationModel.P2P, C6Oracle.Mode.RAW, 2);
    }

    @Test
    void theoryOnRandomRawP2p3() {
        theoryOnRandom(CommunicationModel.P2P, C6Oracle.Mode.RAW, 3);
    }

    /** N of T0.md 12.5: the reachable values of request and reply. */
    @Test
    void numbersOfValues() {
        Map<String, List<Integer>> expected = Map.of("reply1", List.of(4, 4), "reply2", List.of(15, 16), "reply3",
                List.of(54, 68));
        expected.forEach((name, n) -> {
            C6Machine m = C6Programs.MACHINES.get(name);
            List<C6Machine.Reach> found = MODELS.stream().map(x -> m.reach(x, 100_000)).toList();
            found.forEach(r -> assertTrue(r.finite(), name + ": " + r.gaveUp()));
            assertEquals(n, found.stream().map(r -> r.values().size()).toList(), name);
        });
        C6Machine.Reach reply4 = C6Programs.MACHINES.get("reply4").reach(CommunicationModel.ASYN, 100_000);
        assertTrue(reply4.finite(), "reply4: " + reply4.gaveUp());
        assertEquals(189, reply4.values().size());
    }

    /** Finite programs in which no declared state repeats: P^c is P, and the older oracle gives the same executions. */
    @Test
    void withoutRepetitionNothingIsCut() {
        List<C5Program> programs = new ArrayList<>();
        for (CommunicationModel m : MODELS) {
            C5Programs.COUNTED.values().forEach(c -> programs.add(c.make().apply(m)));
            C5Programs.PAYLOAD.values().forEach(c -> programs.add(c.make().apply(m)));
            for (int i = 0; i < 50; i++) {
                programs.add(C5Programs.pick(i, m, i % 2 == 0, true));
            }
        }
        for (C5Program p : programs) {
            C5Oracle.Result old = C5Oracle.explore(p, 200_000);
            for (C6Oracle.Mode mode : C6Oracle.Mode.values()) {
                C6Oracle.Result o = C6Oracle.explore(p, mode, NO_BUDGET, 200_000);
                String where = p.name() + " " + p.model() + " " + mode;
                assertEquals(old.terminals(), o.terminals(), where);
                assertEquals(old.failing(), o.failing(), where);
                assertEquals("0/" + old.complete() + "/" + old.blocked(), o.counts(), where);
                assertFalse(o.inconsistent(), where);
            }
        }
    }

    /** No cut makes these finite: some execution has any number of events. */
    @Test
    void unboundedPrograms() {
        for (String name : C6Programs.UNBOUNDED) {
            for (CommunicationModel m : MODELS) {
                for (int events : new int[] {4, 8, 12}) {
                    assertTrue(C6Oracle.explore(C6Programs.MACHINES.get(name).program(m), C6Oracle.Mode.DECLARED,
                            events, 100_000).exceeded(), name + " " + m + " " + events);
                }
            }
        }
    }

    /**
     * T0 (2) where N is infinite. By the bound on the witness, for each k the executions with at most k events have the
     * same values, with the same smallest sizes; on the side of P^c without a cutoff.
     */
    @Test
    void unboundedProgramsUpToASize() {
        List<String> names = new ArrayList<>(C6Programs.UNBOUNDED);
        names.add("bad-lock");
        List<String> wrong = new ArrayList<>();
        for (String name : names) {
            C6Machine machine = C6Programs.MACHINES.get(name);
            for (CommunicationModel m : MODELS) {
                for (int events : new int[] {4, 8, 10}) {
                    String where = name + " " + m + " up to " + events + " events: ";
                    Executions e = new Executions(machine, C6Oracle.Mode.DECLARED);
                    C6Oracle.Result o = C6Oracle.explore(machine.program(m), C6Oracle.Mode.DECLARED, events,
                            new C6Oracle.Bound(100_000, 10_000_000, Integer.MAX_VALUE), e);
                    C6Machine.Reach reach = machine.reach(m, C6Oracle.Mode.DECLARED, 100_000, Integer.MAX_VALUE,
                            Long.MAX_VALUE, events);
                    log("up-to-a-size", where + o.status().size() + " executions, " + e.values.size() + " values, "
                            + o.gaveUp() + ", " + reach.gaveUp());
                    if (o.overflow() || !reach.finite()) {
                        wrong.add(where + "not compared, " + o.gaveUp() + ", " + reach.gaveUp());
                        continue;
                    }
                    e.wrong.forEach(w -> wrong.add(where + w));
                    smallestWithoutCutoff(reach.sizes(), e).forEach(w -> wrong.add(where + w));
                    definition(e.all).forEach(w -> wrong.add(where + w));
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** More pending messages than a random program may have: 13 of them, by hand one execution of 28 events. */
    @Test
    void manyPendingMessages() {
        C6Machine machine = C6Programs.longBacklog();
        Compared c = theory(machine, CommunicationModel.P2P, C6Oracle.Mode.DECLARED,
                new C6Oracle.Bound(100_000, 10_000_000, Integer.MAX_VALUE), 100_000, 16, 20_000_000);
        log("many-pending-messages", text(c));
        assertEquals(List.of(), c.wrong());
        assertNull(c.gaveUp());
        C6Oracle.Result o = C6Oracle.explore(machine.program(CommunicationModel.P2P), C6Oracle.Mode.DECLARED,
                NO_BUDGET, 100_000);
        assertEquals("1/0/0 {28=1}", o.counts() + " " + o.sizes());
    }

    /**
     * The control for {@link #definition}: an oracle that takes only events of the same process as witnesses. In reply2
     * the ack of the second client has the value of the server's first send (T0.md 12.5).
     */
    @Test
    void tooFewCutoffsAreNoticed() {
        C6Machine machine = C6Programs.MACHINES.get("reply2");
        for (CommunicationModel m : MODELS) {
            for (C6Oracle.Witnesses w : List.of(C6Oracle.Witnesses.CAUSAL, C6Oracle.Witnesses.OWN_PROCESS)) {
                Executions e = new Executions(machine, C6Oracle.Mode.DECLARED);
                C6Oracle.Result o = C6Oracle.explore(machine.program(m), C6Oracle.Mode.DECLARED, NO_BUDGET,
                        new C6Oracle.Bound(100_000, 10_000_000, Integer.MAX_VALUE), w, e);
                assertFalse(o.overflow(), m + " " + w + ": " + o.gaveUp());
                assertEquals(w == C6Oracle.Witnesses.CAUSAL, definition(e.all).isEmpty(), m + " " + w);
            }
        }
    }

    /**
     * O-D violated: the cases that {@link #theory} excludes for programs with O-D. A process fails, stands at a failed
     * assume, or has ended behind a cutoff. T0's P^c does not have the failure; the oracle and the tool find it.
     */
    @Test
    void wrongDeclarationCanPutAnEndBehindACutoff() {
        for (CommunicationModel m : MODELS) {
            for (String name : List.of("bad-cutoff-then-failure", "cutoff-then-assume", "ended-cutoff")) {
                C6Oracle.Result o = C6Oracle.explore(C6Programs.HIDDEN.get(name).apply(m), C6Oracle.Mode.DECLARED,
                        NO_BUDGET, 100_000);
                assertFalse(o.overflow() || o.behindCutoffs().isEmpty(), name + " " + m);
                assertEquals(name.startsWith("bad-") ? Set.of(C5Program.Kind.ASSERT) : Set.of(), o.kinds(), name);
                assertEquals(Set.of(), o.eventKinds(), name + " " + m);
            }
        }
    }

    /** The program of {@code inconsistent/*}: shown by a tested event, and nothing is cut before. */
    @Test
    void wrongDeclarationIsShown() {
        C6Oracle.Result o = C6Oracle.explore(C5Programs.inconsistentDeclaration(), C6Oracle.Mode.DECLARED, NO_BUDGET,
                100_000);
        assertTrue(o.inconsistent());
        assertEquals(0, o.cut());
    }

    /**
     * What a wrong declaration can do: the original program fails, and P^c does not. T0 has O-D as a premise, so this
     * is no counterexample. It records that no key shows the violation.
     */
    @Test
    void wrongDeclarationCanHideAFailure() {
        C5Program p = C6Programs.HIDDEN.get("failure-behind-a-wrong-state").apply(CommunicationModel.ASYN);
        C6Oracle.Result o = C6Oracle.explore(p, C6Oracle.Mode.DECLARED, NO_BUDGET, 100_000);
        assertFalse(o.overflow(), o.gaveUp());
        assertTrue(o.kinds().isEmpty() && !o.inconsistent());
        // Without any cut: the failure comes after 7 events of each process.
        C6Oracle.Result original = C6Oracle.explore(p, C6Oracle.Mode.DECLARED, 20,
                new C6Oracle.Bound(100_000, 10_000_000, Integer.MAX_VALUE), C6Oracle.Witnesses.NONE, v -> { });
        assertEquals(Set.of(C5Program.Kind.ASSERT), original.kinds());
        assertFalse(original.overflow());
    }
}
