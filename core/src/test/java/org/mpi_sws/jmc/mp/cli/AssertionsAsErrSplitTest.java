package org.mpi_sws.jmc.mp.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@code --assertions-as-err} with {@code --split}: the root and every worker run with the option, each result counts
 * its iterations with a failed assertion, and the coordinator sums the committed segments' counts, so the split run
 * prints, exports and exits as the sequential run. Every case runs the launcher in a fresh JVM.
 */
public class AssertionsAsErrSplitTest {

    private static final String PROG = Race.class.getName();

    /** The sequential run's iterations: {@code r} reads two of four messages, in order. */
    private static final int EXECUTIONS = 12;

    /**
     * Four senders {@code s1} … {@code s4} each send their number to {@code r}; {@code r} receives two of them,
     * then checks them. Modes: {@code sum} the check fails when the two numbers sum to a multiple of 3 (4 of the 12
     * executions); {@code all} it always fails; {@code pass} it never does.
     */
    public static final class Race implements MpProgram {
        private final String mode;

        /**
         * Creates the program.
         *
         * @param args the mode
         */
        public Race(String... args) {
            this.mode = args.length == 0 ? "sum" : args[0];
        }

        @Override
        public void run() {
            CommunicationModel m = CommunicationModel.P2P;
            String w = mode;
            MpProcess.Handle r = MpProcess.spawn("r", () -> {
                int a = Channel.recv(m, AssertionsAsErrTest.Value.class).n();
                int b = Channel.recv(m, AssertionsAsErrTest.Value.class).n();
                boolean holds = switch (w) {
                    case "all" -> false;
                    case "pass" -> true;
                    default -> (a + b) % 3 != 0;
                };
                JmcAssert.check(holds, "r read " + a + " and " + b);
            });
            List<MpProcess.Handle> senders = new ArrayList<>();
            for (int i = 1; i <= 4; i++) {
                int v = i;
                senders.add(MpProcess.spawn("s" + i, () -> Channel.send(m, r.tid(), new AssertionsAsErrTest.Value(v))));
            }
            r.await();
            for (MpProcess.Handle h : senders) {
                h.await();
            }
        }

        @Override
        public String programName() {
            return "race";
        }

        @Override
        public String size() {
            return mode;
        }

        @Override
        public CommunicationModel model() {
            return CommunicationModel.P2P;
        }

        @Override
        public List<String> rolesInSpawnOrder() {
            return List.of("r", "s1", "s2", "s3", "s4");
        }
    }

    private static final String[] SPLIT = {"--split", "2", "--k", "1", "--iterations", "0", "--timeout", "120"};

    private static String[] args(String command, String mode, boolean split, String... more) {
        List<String> a = new ArrayList<>(List.of(command, "--program", PROG + ":" + mode, "--seed", "1"));
        if (split) {
            a.addAll(List.of(SPLIT));
        }
        a.addAll(List.of(more));
        return a.toArray(new String[0]);
    }

    private static void expect(int status, NamedCliTest.Out o, String what) {
        assertEquals(status, o.exit(), what + "\n" + o.text());
    }

    /** The printed count of executions with a failed assertion, -1 when the line is absent. */
    private static int assertions(NamedCliTest.Out o) {
        Matcher m = Pattern.compile("assertions: (\\d+) execution\\(s\\) had a failed assertion").matcher(o.stdout());
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static int intAfter(NamedCliTest.Out o, String regex) {
        Matcher m = Pattern.compile(regex).matcher(o.stdout());
        assertTrue(m.find(), regex + "\n" + o.text());
        return Integer.parseInt(m.group(1));
    }

    /** The split run's directory, from its {@code split:} line. */
    private static Path runDir(Path cwd, NamedCliTest.Out o) {
        Matcher m = Pattern.compile("run directory (\\S+)").matcher(o.stdout());
        assertTrue(m.find(), o.text());
        return cwd.resolve(m.group(1));
    }

    /** The committed results ({@code item-*.json}) of a split run. */
    private static List<JsonObject> results(Path runDir) throws Exception {
        List<JsonObject> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(runDir)) {
            for (Path p : s.filter(p -> p.getFileName().toString().matches("item-\\d+\\.json")).sorted().toList()) {
                out.add(JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject());
            }
        }
        return out;
    }

    /** The sum of the multiplicities of an export's summary lines. */
    private static int exported(Path export) throws Exception {
        List<String> lines = Files.readAllLines(export, StandardCharsets.UTF_8);
        int sum = 0;
        for (String l : lines.subList(1, lines.size())) {
            sum += JsonParser.parseString(l).getAsJsonObject().get("n").getAsInt();
        }
        return sum;
    }

    @Test
    void split_equalsSequential_exportCountAndExit() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-sum");
        NamedCliTest.Out seq = NamedCliTest.launchIn(d, args("export", "sum", false, "--out", "seq.jsonl",
                "--assertions-as-err"));
        expect(1, seq, "sequential");
        NamedCliTest.Out par = NamedCliTest.launchIn(d, args("export", "sum", true, "--out", "par.jsonl",
                "--assertions-as-err"));
        expect(1, par, "split");
        assertFalse(par.stdout().contains("(no split"), par.stdout());
        assertEquals(4, assertions(seq), seq.stdout());
        assertEquals(4, assertions(par), par.stdout());
        assertEquals(Files.readString(d.resolve("seq.jsonl")), Files.readString(d.resolve("par.jsonl")));
        NamedCliTest.Out count = NamedCliTest.launchIn(d, args("count", "sum", true, "--assertions-as-err"));
        expect(1, count, "split count");
        assertEquals(4, assertions(count), count.stdout());
    }

    @Test
    void everyExecutionFails_rootAndEachItemCountTheirOwn() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-all");
        NamedCliTest.Out o = NamedCliTest.launchIn(d, args("count", "all", true, "--assertions-as-err"));
        expect(1, o, "split count");
        int ran = intAfter(o, "ran:\\s+(\\d+) iterations");
        int rootR = intAfter(o, "split:\\s+K \\d+, W \\d+, R (\\d+),");
        assertEquals(EXECUTIONS, ran, o.stdout());
        assertEquals(ran, assertions(o), o.stdout());
        List<JsonObject> items = results(runDir(d, o));
        assertFalse(items.isEmpty(), o.stdout());
        int itemSum = 0;
        for (JsonObject env : items) {
            assertEquals(env.get("iterations").getAsInt(), env.get("assertion_iterations").getAsInt(), env.toString());
            itemSum += env.get("assertion_iterations").getAsInt();
        }
        assertTrue(rootR > 0, o.stdout());
        // The root counted exactly its own iterations.
        assertEquals(rootR, assertions(o) - itemSum, o.stdout());
    }

    @Test
    void withoutFailures_theResultCarriesNoCount() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-pass");
        NamedCliTest.Out o = NamedCliTest.launchIn(d, args("count", "pass", true, "--assertions-as-err"));
        expect(0, o, "no failed assertion");
        assertEquals(-1, assertions(o), o.stdout());
        List<JsonObject> items = results(runDir(d, o));
        assertFalse(items.isEmpty(), o.stdout());
        for (JsonObject env : items) {
            assertFalse(env.has("assertion_iterations"), env.toString());
        }
    }

    @Test
    void retriedItem_isCountedOnce() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-retry");
        NamedCliTest.Out o = NamedCliTest.launchIn(d, List.of("-Djmc.split.fault=oom:0:0"),
                args("count", "all", true, "--assertions-as-err"));
        expect(1, o, "split count after a retry");
        Path run = runDir(d, o);
        // Attempt 0 of item 0 failed; its marker was set aside and the item ran again as attempt 1.
        assertTrue(Files.exists(run.resolve("retried-fail-0.0.json")), o.stdout());
        assertTrue(Files.exists(run.resolve("assigned/0.1.json")), o.stdout());
        assertEquals(EXECUTIONS, intAfter(o, "ran:\\s+(\\d+) iterations"), o.stdout());
        assertEquals(EXECUTIONS, assertions(o), o.stdout());
    }

    @Test
    void timedOut_countsTheCommittedSegments() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-timeout");
        List<String> a = new ArrayList<>(List.of(args("export", "all", true, "--out", "s.jsonl",
                "--assertions-as-err")));
        a.set(a.indexOf("120"), "20");
        NamedCliTest.Out o = NamedCliTest.launchIn(d, List.of("-Djmc.split.fault=hang:0:0"),
                a.toArray(new String[0]));
        expect(1, o, "a timed-out run with failed assertions");
        assertTrue(o.stdout().contains("FAILED:     incomplete"), o.stdout());
        int count = assertions(o);
        assertTrue(count > 0 && count < EXECUTIONS, o.stdout());
        // Every execution fails, so the count is the partial export's iterations.
        assertEquals(exported(d.resolve("s.jsonl")), count, o.stdout());
    }

    @Test
    void workerWithTheOtherPolicy_refusesToStart() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-policy");
        List<String> fault = List.of("-Djmc.split.fault=assertions-policy:-1:-1");
        NamedCliTest.Out on = NamedCliTest.launchIn(d, fault, args("count", "all", true, "--assertions-as-err"));
        assertNotEquals(0, on.exit(), on.text());
        assertTrue(on.stdout().contains("the strategy does not summarise failed assertions, but the run does"),
                on.text());
        assertEquals(-1, assertions(on), on.stdout());
        NamedCliTest.Out off = NamedCliTest.launchIn(d, fault, args("count", "pass", true));
        assertNotEquals(0, off.exit(), off.text());
        assertTrue(off.stdout().contains("the strategy summarises failed assertions, but the run does not"),
                off.text());
    }

    @Test
    void withoutTheOption_aSplitRunFailsAsBefore() throws Exception {
        Path d = NamedCliTest.freshDir("split-assert-off");
        NamedCliTest.Out o = NamedCliTest.launchIn(d, args("count", "sum", true));
        assertNotEquals(0, o.exit(), o.text());
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("r read"), o.stdout());
        assertEquals(-1, assertions(o), o.stdout());
    }
}
