package org.mpi_sws.jmc.strategies.must;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * What cutoff runs of the cases {@link #names} gave with the code of commit 6, for the comparison with later code.
 * Unlike the values of {@link C8Recorded}, these come from runs of the tool and are no evidence that a result is right.
 *
 * <p>Recorded from commit 7ab24645 on 2026-12-26, brain04: all of the package {@code strategies.must} as in that
 * commit, the engine observed by {@link C5Recorder}, debug checks on. A value has, separated by {@code " | "}:
 * <ol>
 *   <li>the verdict or the reason, the counts {@code cut/complete/blocked}, those of the blocked by receive/assume, the
 *       number of executions and a digest of them in the order in which they were explored;
 *   <li>the prefix keys: the number of events of the end graphs, of different keys, of cutoffs, of events without a
 *       known key, and a digest that says of each event whether it is a cutoff and which others have its key;
 *   <li>unless SAFE, the detail of the verdict, what the certificate misses, and the text of the failure record.
 * </ol>
 */
final class C8Commit6 {

    static final Map<String, String> VALUES = new LinkedHashMap<>();

    private C8Commit6() {}

    /** The cases of {@link C8Recorded}, and failures after more than one iteration and in more places. */
    static List<String> names() {
        List<String> all = new ArrayList<>(C8Recorded.names());
        for (C5Programs.Where w : C5Programs.Where.values()) {
            C5Cases.MODELS.forEach(m -> all.add("fail/ASSERT/" + w + "/" + m));
        }
        C5Cases.MODELS.forEach(m -> all.add("loop/bad-tick/" + m));
        return all;
    }

    /** The prefix keys of the end graphs of the iterations that were counted. */
    private static final class Keys implements C5Recorder.Hook {
        private final Map<PrefixKey, TreeSet<String>> events = new HashMap<>();
        private final KeyMode mode;
        private Map<String, PrefixKey> current = Map.of();
        private int all;
        private int cutoffs;
        private int unknown;

        Keys(KeyMode mode) {
            this.mode = mode;
        }

        /** The last call of an iteration sees its end graph, with the declaration of every segment. */
        @Override
        public void beforeNext(C5Recorder r, boolean settled) {
            if (!settled) {
                return;
            }
            C5Probe.active = false; // these keys are the test's own, not calls of the engine
            try {
                Graph g = r.graph().copy();
                Map<String, PrefixKey> now = new LinkedHashMap<>();
                for (List<Graph.Node> task : g.tasks().values()) {
                    for (Graph.Node n : task) {
                        PrefixKey k = PrefixKey.of(g, n, mode);
                        boolean cutoff = !k.isUnknown() && PrefixKey.isCutoff(g, n, mode);
                        now.put(n.key.tid() + "." + n.key.idx() + (cutoff ? "#" : ""), k);
                    }
                }
                current = now;
            } finally {
                C5Probe.active = true;
            }
        }

        @Override
        public void afterReset(C5Recorder r, int iteration) {
            if (r.control.latched()) {
                return;
            }
            String execution = r.executions.get(r.executions.size() - 1);
            C5Probe.active = false; // these keys are the test's own, not calls of the engine
            try {
                current.forEach((event, key) -> {
                    all++;
                    cutoffs += event.endsWith("#") ? 1 : 0;
                    if (key.isUnknown()) {
                        unknown++;
                    } else {
                        events.computeIfAbsent(key, k -> new TreeSet<>()).add(execution + " @" + event);
                    }
                });
            } finally {
                C5Probe.active = true;
            }
            current = Map.of();
        }

        String text() {
            return "keys " + all + "/" + events.size() + "/" + cutoffs + "/" + unknown + " "
                    + C8Recorded.digest(events.values().stream().map(x -> String.join("\n", x)).sorted().toList());
        }
    }

    /** The case; its value is printed, and a value other than the recorded one is a difference. */
    static C6Case with(String name) {
        C6Case c = C6Cases.byName(name);
        if (c.hook != C5Recorder.NO_HOOK) {
            throw new IllegalStateException("the case has a hook of its own: " + name);
        }
        Keys keys = new Keys(KeyMode.valueOf(c.mode.name()));
        return c.hook(keys).check(x -> {
            CutoffRun.Result r = x.result();
            Verdict v = r.verdict();
            List<String> parts = new ArrayList<>();
            parts.add((v.kind() == Verdict.Kind.UNKNOWN ? v.reason().name() : v.kind().name()) + " " + C6Adapter.cut(r)
                    + "/" + r.complete() + "/" + r.blocked() + " " + C6Adapter.stuck(r) + " "
                    + x.recorder().executions.size() + " " + C8Recorded.digest(x.recorder().executions));
            parts.add(keys.text());
            if (v.kind() != Verdict.Kind.SAFE) {
                parts.add(line(String.valueOf(v.detail())));
                parts.add("missing " + r.certificate().missing());
                parts.add(C6Adapter.hasRecord(r) ? line(C6Adapter.view(r).text()) : "no record");
            }
            String found = String.join(" | ", parts);
            System.out.println("\n" + C6Child.CASE + "commit6 " + name + "\t" + found);
            x.expect(found.equals(VALUES.get(name)), "found " + found + ", recorded " + VALUES.get(name));
        });
    }

    /** One line, without the number of the process in the path of the report. */
    private static String line(String text) {
        return text.replaceAll("run-[0-9]+", "run-N").strip().replaceAll("\\s*\\R\\s*", " / ");
    }

    private static void at(String name, String... parts) {
        VALUES.put(name, String.join(" | ", parts));
    }

    static {
        at("budget/3/reply1/asyn",
                "BUDGET 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "event budget of 3 used up",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "no record");
        at("budget/3/reply1/p2p",
                "BUDGET 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "event budget of 3 used up",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "no record");
        at("c8/table/ack-mod-2/asyn/DECLARED", "SAFE 1/0/0 0/0 1 6df36ee907b7", "keys 4/4/1/0 caacbd9e7501");
        at("c8/table/ack-mod-2/p2p/DECLARED", "SAFE 1/0/0 0/0 1 6df36ee907b7", "keys 4/4/1/0 caacbd9e7501");
        at("c8/table/counter-assert/asyn/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/counter-assert/p2p/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/declares-idle-idle-x/asyn/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/declares-idle-idle-x/p2p/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/fully-declared/asyn/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/fully-declared/p2p/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/row10/asyn/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=1 started=1 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 choice 0 "
                        + "of 2 after UNKNOWN");
        at("c8/table/row10/p2p/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=1 started=1 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 choice 0 "
                        + "of 2 after UNKNOWN");
        at("c8/table/row13/asyn/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/row13/p2p/DECLARED", "SAFE 1/0/0 0/0 1 405840209db7", "keys 4/4/1/0 9c6283632aa2");
        at("c8/table/row14/asyn/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=1 started=1 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 choice 0 "
                        + "of 2 after UNKNOWN");
        at("c8/table/row14/p2p/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=1 started=1 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 choice 0 "
                        + "of 2 after UNKNOWN");
        at("c8/table/row15/asyn/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=0 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=UNKNOWN / process 3 "
                        + "index=1 role=r1 OPEN initial=UNKNOWN");
        at("c8/table/row15/p2p/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=0 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=UNKNOWN / process 3 "
                        + "index=1 role=r1 OPEN initial=UNKNOWN");
        at("c8/table/row16/asyn/DECLARED", "SAFE 0/4/0 0/0 4 c1a84ea56d44", "keys 8/3/0/0 406731f14847");
        at("c8/table/row16/p2p/DECLARED", "SAFE 0/4/0 0/0 4 c1a84ea56d44", "keys 8/3/0/0 406731f14847");
        at("c8/table/row17/asyn/DECLARED", "SAFE 0/0/2 2/0 2 1be3b8b4babd", "keys 2/1/0/0 f02bb815fcfb");
        at("c8/table/row17/p2p/DECLARED", "SAFE 0/0/2 2/0 2 1be3b8b4babd", "keys 2/1/0/0 f02bb815fcfb");
        at("c8/table/row7/asyn/DECLARED", "SAFE 2/0/0 0/0 2 94527bcf5fdf", "keys 2/1/2/0 6f54f8bf76cb");
        at("c8/table/row7/p2p/DECLARED", "SAFE 2/0/0 0/0 2 94527bcf5fdf", "keys 2/1/2/0 6f54f8bf76cb");
        at("c8/table/row8/asyn/DECLARED", "SAFE 0/1/0 0/0 1 9493cc912e6a", "keys 2/2/0/0 491c300db149");
        at("c8/table/row8/p2p/DECLARED", "SAFE 0/1/0 0/0 1 9493cc912e6a", "keys 2/2/0/0 491c300db149");
        at("c8/table/row9/asyn/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=DECLARED / 2.0 "
                        + "choice 0 of 2 after UNKNOWN / process 3 index=1 role=r1 ENDED initial=NONE");
        at("c8/table/row9/p2p/DECLARED",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=DECLARED / 2.0 "
                        + "choice 0 of 2 after UNKNOWN / process 3 index=1 role=r1 ENDED initial=NONE");
        at("c8/unreported/guard-hides-an-error/asyn/DECLARED",
                "SAFE 1/0/0 0/0 1 a9288782dca7",
                "keys 5/5/1/0 5951cb0afce1");
        at("c8/unreported/guard-hides-an-error/p2p/DECLARED",
                "SAFE 1/0/0 0/0 1 a9288782dca7",
                "keys 5/5/1/0 5951cb0afce1");
        at("corpus/fifo/asyn", "SAFE 0/2/0 0/0 2 b0adda792627", "keys 8/6/0/0 81c99893c931");
        at("corpus/fifo/p2p", "SAFE 0/1/0 0/0 1 759d43c69323", "keys 4/4/0/0 fe294ee4abb6");
        at("corpus/pair/asyn", "SAFE 0/1/0 0/0 1 2a9a7f8c82b6", "keys 2/2/0/0 fa228025df57");
        at("corpus/pair/p2p", "SAFE 0/1/0 0/0 1 2a9a7f8c82b6", "keys 2/2/0/0 fa228025df57");
        at("corpus/race/asyn", "SAFE 0/2/0 0/0 2 cf7c040d34b4", "keys 6/4/0/0 366003d61fbf");
        at("corpus/race/p2p", "SAFE 0/2/0 0/0 2 cf7c040d34b4", "keys 6/4/0/0 366003d61fbf");
        at("corpus/race2/asyn", "SAFE 0/2/0 0/0 2 b6822e93574e", "keys 8/6/0/0 469ddc898a20");
        at("corpus/race2/p2p", "SAFE 0/2/0 0/0 2 b6822e93574e", "keys 8/6/0/0 469ddc898a20");
        at("corpus/three/asyn", "SAFE 0/6/0 0/0 6 701195c7ea44", "keys 36/18/0/0 64bf21ba3088");
        at("corpus/three/p2p", "SAFE 0/3/0 0/0 3 9004b97efaab", "keys 18/11/0/0 584035005835");
        at("corpus/try0/asyn", "SAFE 0/1/0 0/0 1 fc0c88b2e293", "keys 1/1/0/0 1e17cd08a7b5");
        at("corpus/try0/p2p", "SAFE 0/1/0 0/0 1 fc0c88b2e293", "keys 1/1/0/0 1e17cd08a7b5");
        at("corpus/try1/asyn", "SAFE 0/2/0 0/0 2 01c4231f7fcb", "keys 4/3/0/0 d5a0a5231dff");
        at("corpus/try1/p2p", "SAFE 0/2/0 0/0 2 01c4231f7fcb", "keys 4/3/0/0 d5a0a5231dff");
        at("corpus/try3/asyn", "SAFE 0/4/0 0/0 4 0db78ed1697c", "keys 16/7/0/0 020d6ae6a1d1");
        at("corpus/try3/p2p", "SAFE 0/2/0 0/0 2 7a15b4be2ef0", "keys 8/5/0/0 4b2342af0f5d");
        at("fail/ASSERT/AFTER/asyn",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 recv "
                        + "ASYN from 3.0 after UNKNOWN / process 3 index=1 role=r1 OPEN initial=NONE / 3.0 send ASYN "
                        + "to 2 after NONE");
        at("fail/ASSERT/AFTER/p2p",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 recv P2P "
                        + "from 3.0 after UNKNOWN / process 3 index=1 role=r1 OPEN initial=NONE / 3.0 send P2P to 2 "
                        + "after NONE");
        at("fail/ASSERT/INITIAL/asyn",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=0 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=UNKNOWN / process 3 "
                        + "index=1 role=r1 OPEN initial=UNKNOWN");
        at("fail/ASSERT/INITIAL/p2p",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=0 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=UNKNOWN / process 3 "
                        + "index=1 role=r1 OPEN initial=UNKNOWN");
        at("fail/ASSERT/REPLAY/asyn",
                "UNSAFE 0/1/0 0/0 1 9b094ee4a63b",
                "keys 3/3/0/0 f029d30a4415",
                "",
                "missing [itemInProgress, exhausted, completion, threads]",
                "failure-record version=1 process=4 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=3 started=3 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=2 before: "
                        + "complete=1 blocked=0 cut=0 / process 2 index=0 role=r0 OPEN initial=NONE / process 3 "
                        + "index=1 role=r1 OPEN initial=NONE / process 4 index=2 role=r2 FAILING initial=NONE / 4.0 "
                        + "choice 1 of 2 after UNKNOWN");
        at("fail/ASSERT/REPLAY/p2p",
                "UNSAFE 0/1/0 0/0 1 9b094ee4a63b",
                "keys 3/3/0/0 f029d30a4415",
                "",
                "missing [itemInProgress, exhausted, completion, threads]",
                "failure-record version=1 process=4 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=3 started=3 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=2 before: "
                        + "complete=1 blocked=0 cut=0 / process 2 index=0 role=r0 OPEN initial=NONE / process 3 "
                        + "index=1 role=r1 OPEN initial=NONE / process 4 index=2 role=r2 FAILING initial=NONE / 4.0 "
                        + "choice 1 of 2 after UNKNOWN");
        at("fail/ASSERT/REVISIT/asyn",
                "UNSAFE 0/1/0 0/0 1 c38eb43c1e80",
                "keys 3/3/0/0 fdc58b15bfc2",
                "",
                "missing [itemInProgress, exhausted, completion, threads]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=3 started=3 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=2 before: "
                        + "complete=1 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 recv "
                        + "ASYN from 4.0 after UNKNOWN / process 3 index=1 role=r1 OPEN initial=NONE / process 4 "
                        + "index=2 role=r2 OPEN initial=NONE / 4.0 send ASYN to 2 after UNKNOWN");
        at("fail/ASSERT/REVISIT/p2p",
                "UNSAFE 0/1/0 0/0 1 c38eb43c1e80",
                "keys 3/3/0/0 fdc58b15bfc2",
                "",
                "missing [itemInProgress, exhausted, completion, threads]",
                "failure-record version=1 process=2 class=java.lang.AssertionError events=1 main=WAITING "
                        + "created=3 started=3 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=2 before: "
                        + "complete=1 blocked=0 cut=0 / process 2 index=0 role=r0 FAILING initial=NONE / 2.0 recv P2P "
                        + "from 4.0 after UNKNOWN / process 3 index=1 role=r1 OPEN initial=NONE / process 4 index=2 "
                        + "role=r2 OPEN initial=NONE / 4.0 send P2P to 2 after UNKNOWN");
        at("loop/assume/asyn", "SAFE 1/0/1 1/0 2 ec4f297ee6b4", "keys 11/9/1/0 2ba866b55bea");
        at("loop/assume/p2p", "SAFE 1/0/1 1/0 2 ec4f297ee6b4", "keys 11/9/1/0 2ba866b55bea");
        at("loop/bad-tick/asyn",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=3 class=java.lang.AssertionError events=5 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 OPEN initial=DECLARED / 2.0 send "
                        + "ASYN to 3 after DECLARED / 2.1 recv ASYN from 3.1 after DECLARED / 2.2 send ASYN to 3 "
                        + "after DECLARED / 2.3 recv ASYN from 3.3 after DECLARED / 2.4 send ASYN to 3 after DECLARED "
                        + "/ process 3 index=1 role=r1 FAILING initial=DECLARED / 3.0 recv ASYN from 2.0 after "
                        + "DECLARED / 3.1 send ASYN to 2 after DECLARED / 3.2 recv ASYN from 2.2 after DECLARED / 3.3 "
                        + "send ASYN to 2 after DECLARED / 3.4 recv ASYN from 2.4 after UNKNOWN");
        at("loop/bad-tick/p2p",
                "UNSAFE 0/0/0 0/0 0 e3b0c44298fc",
                "keys 0/0/0/0 e3b0c44298fc",
                "",
                "missing [itemInProgress, exhausted, completion, threads, processes]",
                "failure-record version=1 process=3 class=java.lang.AssertionError events=5 main=WAITING "
                        + "created=2 started=2 / keys=DECLARED setupMillis=30000 iterationMillis=60000 "
                        + "drainMillis=10000 totalMillis=0 maxEvents=100000 "
                        + "failures=[org.mpi_sws.jmc.strategies.must.C5Program$Declared] / iteration=1 before: "
                        + "complete=0 blocked=0 cut=0 / process 2 index=0 role=r0 OPEN initial=DECLARED / 2.0 send "
                        + "P2P to 3 after DECLARED / 2.1 recv P2P from 3.1 after DECLARED / 2.2 send P2P to 3 after "
                        + "DECLARED / 2.3 recv P2P from 3.3 after DECLARED / 2.4 send P2P to 3 after DECLARED / "
                        + "process 3 index=1 role=r1 FAILING initial=DECLARED / 3.0 recv P2P from 2.0 after DECLARED "
                        + "/ 3.1 send P2P to 2 after DECLARED / 3.2 recv P2P from 2.2 after DECLARED / 3.3 send P2P "
                        + "to 2 after DECLARED / 3.4 recv P2P from 2.4 after UNKNOWN");
        at("loop/cut-then-complete/asyn", "SAFE 2/1/0 0/0 3 bcc36b12fad6", "keys 5/2/2/0 e907608c26b3");
        at("loop/cut-then-complete/p2p", "SAFE 2/1/0 0/0 3 bcc36b12fad6", "keys 5/2/2/0 e907608c26b3");
        at("loop/every-end/asyn", "SAFE 2/1/2 1/1 5 74c42e8e86ba", "keys 7/4/2/0 8cfe2534e851");
        at("loop/every-end/p2p", "SAFE 2/1/2 1/1 5 74c42e8e86ba", "keys 7/4/2/0 8cfe2534e851");
        at("loop/lasso/asyn", "SAFE 4/0/0 0/0 4 2760941758cf", "keys 8/1/4/0 7c57a62ae49c");
        at("loop/lasso/p2p", "SAFE 4/0/0 0/0 4 2760941758cf", "keys 8/1/4/0 7c57a62ae49c");
        at("loop/mutex2/asyn", "SAFE 2/0/0 0/0 2 65f667c0ae1d", "keys 16/13/2/0 5f497634a69c");
        at("loop/mutex2/p2p", "SAFE 2/0/0 0/0 2 65f667c0ae1d", "keys 16/13/2/0 5f497634a69c");
        at("loop/no-receiver/asyn", "SAFE 0/1/0 0/0 1 8789c58a5f09", "keys 3/3/0/0 35e220f56867");
        at("loop/no-receiver/p2p", "SAFE 0/1/0 0/0 1 8789c58a5f09", "keys 3/3/0/0 35e220f56867");
        at("loop/other-execution/asyn", "SAFE 0/6/0 0/0 6 d238af8c29a8", "keys 12/2/0/0 0ba4e5b7f802");
        at("loop/other-execution/p2p", "SAFE 0/6/0 0/0 6 d238af8c29a8", "keys 12/2/0/0 0ba4e5b7f802");
        at("loop/ping/asyn", "SAFE 1/0/0 0/0 1 a1d4e029b7fd", "keys 5/5/1/0 a6f7336a5a23");
        at("loop/ping/p2p", "SAFE 1/0/0 0/0 1 a1d4e029b7fd", "keys 5/5/1/0 a6f7336a5a23");
        at("loop/reply1/asyn", "SAFE 1/0/0 0/0 1 79bdd1b23dd4", "keys 4/4/1/0 6a2811a031a3");
        at("loop/reply1/p2p", "SAFE 1/0/0 0/0 1 79bdd1b23dd4", "keys 4/4/1/0 6a2811a031a3");
        at("loop/reply2-choose3/asyn", "SAFE 18/0/0 0/0 18 35f7730849d2", "keys 180/22/36/0 70bde704d63c");
        at("loop/reply2-choose3/p2p", "SAFE 18/0/0 0/0 18 35f7730849d2", "keys 180/23/36/0 8f4d6937df77");
        at("loop/reply2/asyn", "SAFE 2/0/0 0/0 2 b5cae3b28fde", "keys 16/10/4/0 dd879113b2bb");
        at("loop/reply2/p2p", "SAFE 2/0/0 0/0 2 b5cae3b28fde", "keys 16/11/4/0 121abe05a1d5");
        at("loop/reply3/asyn", "SAFE 6/0/0 0/0 6 0977344c8921", "keys 72/23/18/0 24ecd71b7932");
        at("loop/reply3/p2p", "SAFE 6/0/0 0/0 6 0977344c8921", "keys 72/34/18/0 84cf532ed349");
        at("loop/resource/asyn", "SAFE 2/0/0 0/0 2 d5aa785ee067", "keys 32/29/2/0 09ef12fd7959");
        at("loop/resource/p2p", "SAFE 2/0/0 0/0 2 d5aa785ee067", "keys 32/29/2/0 09ef12fd7959");
        at("loop/revisit-cuts/asyn", "SAFE 1/0/1 1/0 2 c9a073596331", "keys 11/7/1/0 6cc66998e78c");
        at("loop/revisit-cuts/p2p", "SAFE 1/0/1 1/0 2 c9a073596331", "keys 11/7/1/0 6cc66998e78c");
        at("loop/revisit-uncuts/asyn", "SAFE 1/0/1 1/0 2 a8741ee9796b", "keys 11/7/1/0 61b2b4fa09fa");
        at("loop/revisit-uncuts/p2p", "SAFE 1/0/1 1/0 2 a8741ee9796b", "keys 11/7/1/0 61b2b4fa09fa");
        at("loop/ring3/asyn", "SAFE 1/0/0 0/0 1 0b3ce2c99fb0", "keys 6/6/1/0 2b4db1c0fc26");
        at("loop/ring3/p2p", "SAFE 1/0/0 0/0 1 0b3ce2c99fb0", "keys 6/6/1/0 2b4db1c0fc26");
        at("loop/senders3/asyn", "SAFE 0/3/0 0/0 3 47898ca60661", "keys 12/6/0/0 5db06fd3a6af");
        at("loop/senders3/p2p", "SAFE 0/3/0 0/0 3 47898ca60661", "keys 12/6/0/0 5db06fd3a6af");
        at("loop/silent/asyn", "SAFE 0/1/0 0/0 1 d335b400a74b", "keys 0/0/0/0 e3b0c44298fc");
        at("loop/silent/p2p", "SAFE 0/1/0 0/0 1 d335b400a74b", "keys 0/0/0/0 e3b0c44298fc");
        at("raw/assume/asyn", "SAFE 1/0/1 1/0 2 5f0e1a7c9454", "keys 13/10/1/0 f2607daf4565");
        at("raw/assume/p2p", "SAFE 1/0/1 1/0 2 5f0e1a7c9454", "keys 13/10/1/0 f2607daf4565");
        at("raw/ping/asyn", "SAFE 1/0/0 0/0 1 15b46ff1b6a2", "keys 7/6/1/0 104836ebaac2");
        at("raw/ping/p2p", "SAFE 1/0/0 0/0 1 15b46ff1b6a2", "keys 7/6/1/0 104836ebaac2");
        at("raw/reply1/asyn", "SAFE 1/0/0 0/0 1 3ffe7365387b", "keys 6/5/1/0 6650c183f740");
        at("raw/reply1/p2p", "SAFE 1/0/0 0/0 1 3ffe7365387b", "keys 6/5/1/0 6650c183f740");
        at("raw/reply2/asyn", "SAFE 8/0/0 0/0 8 315614ef9ccb", "keys 96/18/8/0 f3a55e7e9d48");
        at("raw/reply2/p2p", "SAFE 8/0/0 0/0 8 315614ef9ccb", "keys 96/18/8/0 f3a55e7e9d48");
    }
}
