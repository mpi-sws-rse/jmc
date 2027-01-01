package org.mpi_sws.jmc.strategies.must;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Results that cutoff runs must have by the specification: the verdict and, for SAFE, the counts {@code
 * cut/complete/blocked}, the number of executions, and a digest of the set of them with the status of each process.
 * The values are those of {@link C6Oracle}; none comes from a run of the tool, so they say nothing about what an
 * earlier commit gave. For that see {@link C8Commit6}.
 */
final class C8Recorded {

    static final Map<String, String> VALUES = new LinkedHashMap<>();

    private C8Recorded() {}

    /** The cases of {@link C6Cases} that are recorded. */
    static List<String> names() {
        List<String> all = new ArrayList<>();
        for (String x : List.of("reply1", "reply2", "reply2-choose3", "reply3", "ring3", "mutex2", "resource", "lasso",
                "cut-then-complete", "other-execution", "revisit-uncuts", "revisit-cuts", "every-end", "assume",
                "senders3", "no-receiver", "silent", "ping")) {
            C5Cases.MODELS.forEach(m -> all.add("loop/" + x + "/" + m));
        }
        for (String x : List.of("reply1", "reply2", "ping", "assume")) {
            C5Cases.MODELS.forEach(m -> all.add("raw/" + x + "/" + m));
        }
        C5Programs.COUNTED.keySet().stream().limit(8).forEach(x -> C5Cases.MODELS.forEach(
                m -> all.add("corpus/" + x + "/" + m)));
        for (String x : C8Programs.NORMAL.keySet()) {
            C5Cases.MODELS.forEach(m -> all.add("c8/" + x + "/" + m + "/DECLARED"));
        }
        C5Cases.MODELS.forEach(m -> all.add("budget/3/reply1/" + m));
        return all;
    }

    static String of(String verdict, String counts, Collection<String> executions) {
        if (!verdict.equals("SAFE")) {
            return verdict;
        }
        return verdict + " " + counts + " " + executions.size() + " " + digest(executions.stream().sorted().toList());
    }

    static String digest(List<String> texts) {
        try {
            byte[] sum = MessageDigest.getInstance("SHA-256").digest(String.join("\n", texts)
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sum, 0, 6);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The value by the oracle; no code of the tool runs. */
    static String byOracle(String name) {
        C6Case c = C6Cases.byName(name);
        C6Oracle.Result o = C6Oracle.explore(c.program, c.mode, c.maxEvents < 0 ? Integer.MAX_VALUE
                : (int) c.maxEvents, 150_000);
        if (o.overflow() || o.inconsistent()) {
            throw new IllegalStateException(name + ": " + o.gaveUp());
        }
        return of(!o.kinds().isEmpty() ? "UNSAFE" : o.exceeded() ? "BUDGET" : "SAFE", o.counts(), o.terminals());
    }

    /** The case, with the recorded value as a further expectation. */
    static C6Case with(String name) {
        C6Case c = C6Cases.byName(name);
        return c.check(x -> {
            Verdict v = x.result().verdict();
            String found = of(v.kind() == Verdict.Kind.UNKNOWN ? v.reason().name() : v.kind().name(),
                    C6Adapter.cut(x.result()) + "/" + x.result().complete() + "/" + x.result().blocked(),
                    x.recorder().executions);
            x.expect(found.equals(VALUES.get(name)), "found " + found + ", recorded " + VALUES.get(name));
        });
    }

    private static void at(String name, String value) {
        VALUES.put(name, value);
    }

    static {
        at("budget/3/reply1/asyn", "BUDGET");
        at("budget/3/reply1/p2p", "BUDGET");
        at("c8/table/ack-mod-2/asyn/DECLARED", "SAFE 1/0/0 1 6df36ee907b7");
        at("c8/table/ack-mod-2/p2p/DECLARED", "SAFE 1/0/0 1 6df36ee907b7");
        at("c8/table/counter-assert/asyn/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/counter-assert/p2p/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/declares-idle-idle-x/asyn/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/declares-idle-idle-x/p2p/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/fully-declared/asyn/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/fully-declared/p2p/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/row10/asyn/DECLARED", "UNSAFE");
        at("c8/table/row10/p2p/DECLARED", "UNSAFE");
        at("c8/table/row13/asyn/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/row13/p2p/DECLARED", "SAFE 1/0/0 1 405840209db7");
        at("c8/table/row14/asyn/DECLARED", "UNSAFE");
        at("c8/table/row14/p2p/DECLARED", "UNSAFE");
        at("c8/table/row15/asyn/DECLARED", "UNSAFE");
        at("c8/table/row15/p2p/DECLARED", "UNSAFE");
        at("c8/table/row16/asyn/DECLARED", "SAFE 0/4/0 4 c1a84ea56d44");
        at("c8/table/row16/p2p/DECLARED", "SAFE 0/4/0 4 c1a84ea56d44");
        at("c8/table/row17/asyn/DECLARED", "SAFE 0/0/2 2 1be3b8b4babd");
        at("c8/table/row17/p2p/DECLARED", "SAFE 0/0/2 2 1be3b8b4babd");
        at("c8/table/row7/asyn/DECLARED", "SAFE 2/0/0 2 94527bcf5fdf");
        at("c8/table/row7/p2p/DECLARED", "SAFE 2/0/0 2 94527bcf5fdf");
        at("c8/table/row8/asyn/DECLARED", "SAFE 0/1/0 1 9493cc912e6a");
        at("c8/table/row8/p2p/DECLARED", "SAFE 0/1/0 1 9493cc912e6a");
        at("c8/table/row9/asyn/DECLARED", "UNSAFE");
        at("c8/table/row9/p2p/DECLARED", "UNSAFE");
        at("c8/unreported/guard-hides-an-error/asyn/DECLARED", "SAFE 1/0/0 1 a9288782dca7");
        at("c8/unreported/guard-hides-an-error/p2p/DECLARED", "SAFE 1/0/0 1 a9288782dca7");
        at("corpus/fifo/asyn", "SAFE 0/2/0 2 b0adda792627");
        at("corpus/fifo/p2p", "SAFE 0/1/0 1 759d43c69323");
        at("corpus/pair/asyn", "SAFE 0/1/0 1 2a9a7f8c82b6");
        at("corpus/pair/p2p", "SAFE 0/1/0 1 2a9a7f8c82b6");
        at("corpus/race2/asyn", "SAFE 0/2/0 2 b6822e93574e");
        at("corpus/race2/p2p", "SAFE 0/2/0 2 b6822e93574e");
        at("corpus/race/asyn", "SAFE 0/2/0 2 cf7c040d34b4");
        at("corpus/race/p2p", "SAFE 0/2/0 2 cf7c040d34b4");
        at("corpus/three/asyn", "SAFE 0/6/0 6 020a7fa14348");
        at("corpus/three/p2p", "SAFE 0/3/0 3 9004b97efaab");
        at("corpus/try0/asyn", "SAFE 0/1/0 1 fc0c88b2e293");
        at("corpus/try0/p2p", "SAFE 0/1/0 1 fc0c88b2e293");
        at("corpus/try1/asyn", "SAFE 0/2/0 2 61e51d5ecb14");
        at("corpus/try1/p2p", "SAFE 0/2/0 2 61e51d5ecb14");
        at("corpus/try3/asyn", "SAFE 0/4/0 4 68dc50550367");
        at("corpus/try3/p2p", "SAFE 0/2/0 2 99f518d8ac43");
        at("loop/assume/asyn", "SAFE 1/0/1 2 ab24c0ad4a86");
        at("loop/assume/p2p", "SAFE 1/0/1 2 ab24c0ad4a86");
        at("loop/cut-then-complete/asyn", "SAFE 2/1/0 3 bcc36b12fad6");
        at("loop/cut-then-complete/p2p", "SAFE 2/1/0 3 bcc36b12fad6");
        at("loop/every-end/asyn", "SAFE 2/1/2 5 74c42e8e86ba");
        at("loop/every-end/p2p", "SAFE 2/1/2 5 74c42e8e86ba");
        at("loop/lasso/asyn", "SAFE 4/0/0 4 2760941758cf");
        at("loop/lasso/p2p", "SAFE 4/0/0 4 2760941758cf");
        at("loop/mutex2/asyn", "SAFE 2/0/0 2 65f667c0ae1d");
        at("loop/mutex2/p2p", "SAFE 2/0/0 2 65f667c0ae1d");
        at("loop/no-receiver/asyn", "SAFE 0/1/0 1 8789c58a5f09");
        at("loop/no-receiver/p2p", "SAFE 0/1/0 1 8789c58a5f09");
        at("loop/other-execution/asyn", "SAFE 0/6/0 6 d238af8c29a8");
        at("loop/other-execution/p2p", "SAFE 0/6/0 6 d238af8c29a8");
        at("loop/ping/asyn", "SAFE 1/0/0 1 a1d4e029b7fd");
        at("loop/ping/p2p", "SAFE 1/0/0 1 a1d4e029b7fd");
        at("loop/reply1/asyn", "SAFE 1/0/0 1 79bdd1b23dd4");
        at("loop/reply1/p2p", "SAFE 1/0/0 1 79bdd1b23dd4");
        at("loop/reply2/asyn", "SAFE 2/0/0 2 b5cae3b28fde");
        at("loop/reply2-choose3/asyn", "SAFE 18/0/0 18 35f7730849d2");
        at("loop/reply2-choose3/p2p", "SAFE 18/0/0 18 35f7730849d2");
        at("loop/reply2/p2p", "SAFE 2/0/0 2 b5cae3b28fde");
        at("loop/reply3/asyn", "SAFE 6/0/0 6 d58a13cf0c3f");
        at("loop/reply3/p2p", "SAFE 6/0/0 6 d58a13cf0c3f");
        at("loop/resource/asyn", "SAFE 2/0/0 2 d5aa785ee067");
        at("loop/resource/p2p", "SAFE 2/0/0 2 d5aa785ee067");
        at("loop/revisit-cuts/asyn", "SAFE 1/0/1 2 c9a073596331");
        at("loop/revisit-cuts/p2p", "SAFE 1/0/1 2 c9a073596331");
        at("loop/revisit-uncuts/asyn", "SAFE 1/0/1 2 a8741ee9796b");
        at("loop/revisit-uncuts/p2p", "SAFE 1/0/1 2 a8741ee9796b");
        at("loop/ring3/asyn", "SAFE 1/0/0 1 0b3ce2c99fb0");
        at("loop/ring3/p2p", "SAFE 1/0/0 1 0b3ce2c99fb0");
        at("loop/senders3/asyn", "SAFE 0/3/0 3 47898ca60661");
        at("loop/senders3/p2p", "SAFE 0/3/0 3 47898ca60661");
        at("loop/silent/asyn", "SAFE 0/1/0 1 d335b400a74b");
        at("loop/silent/p2p", "SAFE 0/1/0 1 d335b400a74b");
        at("raw/assume/asyn", "SAFE 1/0/1 2 5f0e1a7c9454");
        at("raw/assume/p2p", "SAFE 1/0/1 2 5f0e1a7c9454");
        at("raw/ping/asyn", "SAFE 1/0/0 1 15b46ff1b6a2");
        at("raw/ping/p2p", "SAFE 1/0/0 1 15b46ff1b6a2");
        at("raw/reply1/asyn", "SAFE 1/0/0 1 3ffe7365387b");
        at("raw/reply1/p2p", "SAFE 1/0/0 1 3ffe7365387b");
        at("raw/reply2/asyn", "SAFE 8/0/0 8 507b9b78dfb3");
        at("raw/reply2/p2p", "SAFE 8/0/0 8 507b9b78dfb3");
    }
}
