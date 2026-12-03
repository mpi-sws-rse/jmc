package org.mpi_sws.jmc.mp.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * {@code --assertions-as-err}: a failed {@code JmcAssert.check} in a process other than main stops that process only,
 * with status {@code err}; the others run on, main's await of it returns, and count and export exit 1. Without the
 * option every failed check fails the run as before. Every case runs the launcher in a fresh JVM.
 */
public class AssertionsAsErrTest {

    private static final String PROG = Asserts.class.getName();

    /**
     * Three processes. {@code b} chooses 1 or 2, sends it to {@code c}, then checks that it did not choose 2;
     * {@code c} receives it and sends a message to {@code d}; {@code d} receives twice, so it always blocks. Modes:
     * {@code plain} as above; {@code finally} {@code b} fails its check unconditionally and sends from a finally
     * block; {@code replace} the finally block throws another exception; {@code caught} {@code b} catches its failed
     * check and returns; {@code guard} {@code c}'s receive guard fails a check; {@code main} main fails a check;
     * {@code twice} {@code b} and {@code c} both fail a check after their messages; {@code early} {@code b} fails its
     * check before any event; {@code second} {@code b} fails a second check in a finally block; {@code plainassume}
     * as {@code plain}, with a failed {@code MpProcess.assume} in a finally block after the failed check;
     * {@code norole} as {@code plain}, declaring a role {@code e} it never spawns, so no execution can be exported;
     * {@code stale} {@code d} fails a check after its second receive, which no execution reaches.
     */
    public static final class Asserts implements MpProgram {
        private final String mode;

        /**
         * Creates the program.
         *
         * @param args the mode
         */
        public Asserts(String... args) {
            this.mode = args.length == 0 ? "plain" : args[0];
        }

        @Override
        public void run() {
            CommunicationModel m = CommunicationModel.P2P;
            String w = mode;
            Tid[] cTid = new Tid[1];
            MpProcess.Handle d = MpProcess.spawn("d", () -> {
                Channel.recv(m);
                Channel.recv(m);
                // Reached only by a thread woken after its iteration ended: it must not count in any iteration.
                JmcAssert.check(!w.equals("stale"), "d ran past its block");
            });
            MpProcess.Handle c = MpProcess.spawn("c", () -> {
                if (w.equals("guard")) {
                    Channel.recv(m, v -> {
                        JmcAssert.check(false, "the guard failed");
                        return true;
                    });
                } else if (!w.equals("early")) {
                    Channel.recv(m);
                }
                Channel.send(m, d.tid(), new Value(10));
                JmcAssert.check(!w.equals("twice"), "c failed too");
            });
            cTid[0] = c.tid();
            MpProcess.Handle b = MpProcess.spawn("b", () -> {
                switch (w) {
                    case "plain", "twice", "norole" -> {
                        int n = Nondet.choose(List.of(1, 2));
                        Channel.send(m, cTid[0], new Value(n));
                        JmcAssert.check(n != 2, "b chose 2");
                    }
                    case "plainassume" -> {
                        int n = Nondet.choose(List.of(1, 2));
                        Channel.send(m, cTid[0], new Value(n));
                        try {
                            JmcAssert.check(n != 2, "b chose 2");
                        } finally {
                            if (n == 2) {
                                MpProcess.assume(false);
                            }
                        }
                    }
                    case "finally" -> {
                        try {
                            JmcAssert.check(false, "b failed");
                        } finally {
                            Channel.send(m, cTid[0], new Value(1));
                        }
                    }
                    case "replace" -> {
                        Channel.send(m, cTid[0], new Value(1));
                        try {
                            JmcAssert.check(false, "b failed");
                        } finally {
                            throw new IllegalStateException("cleanup failed");
                        }
                    }
                    case "caught" -> {
                        Channel.send(m, cTid[0], new Value(1));
                        try {
                            JmcAssert.check(false, "b failed");
                        } catch (AssertionError e) {
                            // returns normally
                        }
                    }
                    case "early" -> JmcAssert.check(false, "b failed first");
                    case "second" -> {
                        Channel.send(m, cTid[0], new Value(1));
                        try {
                            JmcAssert.check(false, "first");
                        } finally {
                            JmcAssert.check(false, "second");
                        }
                    }
                    default -> Channel.send(m, cTid[0], new Value(1));
                }
            });
            b.await();
            c.await();
            JmcAssert.check(!w.equals("main"), "main failed");
            d.await();
        }

        @Override
        public String programName() {
            return "asserts";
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
            return mode.equals("norole") ? List.of("d", "c", "b", "e") : List.of("d", "c", "b");
        }
    }

    /**
     * A value.
     *
     * @param n the value
     */
    @Tag("Value")
    public record Value(int n) implements MpMessage {}

    private static NamedCliTest.Out launch(Path d, String... args) throws Exception {
        return NamedCliTest.launchIn(d, args);
    }

    private static void expect(int status, NamedCliTest.Out o, String what) {
        assertEquals(status, o.exit(), what + "\n" + o.text());
    }

    private static List<String> lines(Path f) throws Exception {
        return Files.readAllLines(f, StandardCharsets.UTF_8);
    }

    @Test
    void plain_exportGivesErrAndExitsOne_othersRunOn() throws Exception {
        Path d = NamedCliTest.freshDir("plain");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":plain", "--seed", "1", "--out", "s.jsonl",
                "--assertions-as-err");
        expect(1, o, "an execution had a failed assertion");
        assertTrue(o.stdout().contains("assertions: 1 execution(s) had a failed assertion"), o.stdout());
        List<String> s = lines(d.resolve("s.jsonl"));
        assertEquals(3, s.size(), String.join("\n", s));
        String err = s.stream().filter(l -> l.contains("\"b\":\"err\"")).findFirst().orElseThrow();
        // c received b's 2 and sent on; d received it and blocked on its second receive.
        assertTrue(err.contains("\"c\":\"done\"") && err.contains("\"d\":\"blocked\""), err);
        assertTrue(s.stream().anyMatch(l -> l.contains("\"b\":\"done\"")), String.join("\n", s));
        NamedCliTest.Out c = launch(d, "count", "--program", PROG + ":plain", "--seed", "1", "--assertions-as-err");
        expect(1, c, "count");
        assertTrue(c.stdout().contains("assertions: 1 execution(s)"), c.stdout());
    }

    @Test
    void withoutTheOption_theRunFailsAsBefore() throws Exception {
        Path d = NamedCliTest.freshDir("off");
        NamedCliTest.Out o = launch(d, "count", "--program", PROG + ":plain", "--seed", "1");
        expect(1, o, "today's failure");
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("b chose 2"), o.stdout());
        assertFalse(o.stdout().contains("assertions:"), o.stdout());
    }

    @Test
    void eventAfterTheFailedCheck_isRefused() throws Exception {
        Path d = NamedCliTest.freshDir("finally");
        NamedCliTest.Out o = launch(d, "count", "--program", PROG + ":finally", "--seed", "1",
                "--assertions-as-err");
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("after its failed assertion"), o.stdout());
        assertFalse(o.stdout().contains("assertions:"), o.stdout());
    }

    @Test
    void secondFailedCheck_isRefused() throws Exception {
        Path d = NamedCliTest.freshDir("second");
        for (String strategy : List.of("must", "mp-random")) {
            NamedCliTest.Out o = launch(d, "count", "--program", PROG + ":second", "--strategy", strategy,
                    "--iterations", strategy.equals("must") ? "0" : "5", "--seed", "1", "--assertions-as-err");
            assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("second JmcAssert.check"),
                    strategy + "\n" + o.stdout());
            assertFalse(o.stdout().contains("assertions:"), o.stdout());
        }
    }

    @Test
    void replacementException_isAnOrdinaryFailure() throws Exception {
        Path d = NamedCliTest.freshDir("replace");
        NamedCliTest.Out o = launch(d, "count", "--program", PROG + ":replace", "--seed", "1",
                "--assertions-as-err");
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("cleanup failed"), o.stdout());
        assertFalse(o.stdout().contains("assertions:"), o.stdout());
    }

    @Test
    void caughtFailedCheck_stillGivesErr() throws Exception {
        Path d = NamedCliTest.freshDir("caught");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":caught", "--seed", "1", "--out", "s.jsonl",
                "--assertions-as-err");
        expect(1, o, "caught");
        List<String> s = lines(d.resolve("s.jsonl"));
        assertTrue(s.stream().anyMatch(l -> l.contains("\"b\":\"err\"")), String.join("\n", s));
    }

    @Test
    void guardAssertion_isAGuardFault() throws Exception {
        Path d = NamedCliTest.freshDir("guard");
        NamedCliTest.Out o = launch(d, "count", "--program", PROG + ":guard", "--seed", "1", "--assertions-as-err");
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("receive guard of process")
                && o.stdout().contains("the guard failed"), o.stdout());
        assertFalse(o.stdout().contains("assertions:"), o.stdout());
    }

    @Test
    void mainAssertion_failsTheRun() throws Exception {
        Path d = NamedCliTest.freshDir("main");
        NamedCliTest.Out o = launch(d, "count", "--program", PROG + ":main", "--seed", "1", "--assertions-as-err");
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("main failed"), o.stdout());
    }

    @Test
    void twoFailingProcesses_countedOnce() throws Exception {
        Path d = NamedCliTest.freshDir("twice");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":twice", "--seed", "1", "--out", "s.jsonl",
                "--assertions-as-err");
        expect(1, o, "twice");
        // Both executions have c's failure; the one where b chose 2 has b's too.
        assertTrue(o.stdout().contains("assertions: 2 execution(s)"), o.stdout());
        List<String> s = lines(d.resolve("s.jsonl"));
        assertTrue(s.stream().anyMatch(l -> l.contains("\"b\":\"err\"") && l.contains("\"c\":\"err\"")),
                String.join("\n", s));
    }

    @Test
    void failedCheckBeforeAnyEvent_givesErrWithAnEmptyWord() throws Exception {
        Path d = NamedCliTest.freshDir("early");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":early", "--seed", "1", "--out", "s.jsonl",
                "--assertions-as-err");
        expect(1, o, "early");
        List<String> s = lines(d.resolve("s.jsonl"));
        assertTrue(s.stream().anyMatch(l -> l.contains("\"b\":\"err\"")), String.join("\n", s));
    }

    @Test
    void mpRandom_exportAndCount() throws Exception {
        Path d = NamedCliTest.freshDir("random");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":plain", "--strategy", "mp-random",
                "--iterations", "40", "--seed", "1", "--out", "s.jsonl", "--assertions-as-err");
        expect(1, o, "mp-random export");
        assertTrue(o.stdout().contains("assertions: "), o.stdout());
        List<String> s = lines(d.resolve("s.jsonl"));
        assertTrue(s.stream().anyMatch(l -> l.contains("\"b\":\"err\"") && l.contains("\"c\":\"done\"")),
                String.join("\n", s));
        NamedCliTest.Out c = launch(d, "count", "--program", PROG + ":plain", "--strategy", "mp-random",
                "--iterations", "40", "--seed", "1", "--assertions-as-err");
        expect(1, c, "mp-random count");
        NamedCliTest.Out f = launch(d, "count", "--program", PROG + ":finally", "--strategy", "mp-random",
                "--iterations", "5", "--seed", "1", "--assertions-as-err");
        assertTrue(f.stdout().contains("FAILED:") && f.stdout().contains("after its failed assertion"), f.stdout());
        NamedCliTest.Out g = launch(d, "count", "--program", PROG + ":guard", "--strategy", "mp-random",
                "--iterations", "5", "--seed", "1", "--assertions-as-err");
        assertTrue(g.stdout().contains("FAILED:") && g.stdout().contains("receive guard"), g.stdout());
        assertFalse(g.stdout().contains("assertions:"), g.stdout());
    }

    @Test
    void graphStoreAndWitness_carryTheError_andTheGraphReplays() throws Exception {
        Path d = NamedCliTest.freshDir("graphs");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":plain", "--seed", "1", "--out", "s.jsonl",
                "--graphs", "store.jsonl", "--assertions-as-err");
        expect(1, o, "export with graphs");
        List<String> store = lines(d.resolve("store.jsonl"));
        String err = store.stream().filter(l -> l.contains("{\"e\":\"ERROR\",\"msg\":\"b chose 2\"}")).findFirst()
                .orElseThrow(() -> new AssertionError(String.join("\n", store)));
        Files.writeString(d.resolve("g.json"), err + "\n", StandardCharsets.UTF_8);
        NamedCliTest.Out r = launch(d, "replay", "--graph", "g.json", "--allow-source-change");
        expect(0, r, "the err graph replays");
        assertTrue(r.stdout().contains("replay: reproduced ("), r.stdout());

        // Another message: a deviation at the failed check.
        Files.writeString(d.resolve("m.json"), err.replace("b chose 2", "b chose 3") + "\n", StandardCharsets.UTF_8);
        NamedCliTest.Out m = launch(d, "replay", "--graph", "m.json", "--allow-source-change");
        expect(1, m, "changed message");
        assertTrue(m.stdout().contains("replay: deviation") && m.stdout().contains("message"), m.stdout());
        // The graph says the process ended normally, but it fails its check: a deviation.
        Files.writeString(d.resolve("u.json"), err.replace("{\"e\":\"ERROR\",\"msg\":\"b chose 2\"}",
                "{\"e\":\"END\"}") + "\n", StandardCharsets.UTF_8);
        NamedCliTest.Out u = launch(d, "replay", "--graph", "u.json", "--allow-source-change");
        expect(1, u, "unexpected assertion");
        assertTrue(u.stdout().contains("replay: deviation"), u.stdout());

        // The program raises an event after the failed check that the graph's ERROR ends: a deviation, not a failure.
        Files.writeString(d.resolve("a.json"), err.replace("\"args\":[\"plain\"]", "\"args\":[\"plainassume\"]")
                + "\n", StandardCharsets.UTF_8);
        assertTrue(Files.readString(d.resolve("a.json")).contains("plainassume"), err);
        NamedCliTest.Out a = launch(d, "replay", "--graph", "a.json", "--allow-source-change");
        expect(1, a, "event after the assertion");
        assertTrue(a.stdout().contains("replay: deviation") && a.stdout().contains("overrun"), a.stdout());

        // The online check's witness of an uncovered err execution prints the ERROR line.
        List<String> spec = lines(d.resolve("s.jsonl"));
        List<String> noErr = new java.util.ArrayList<>(List.of(spec.get(0)));
        spec.stream().skip(1).filter(l -> !l.contains("\"err\"")).forEach(noErr::add);
        Files.write(d.resolve("spec.jsonl"), noErr, StandardCharsets.UTF_8);
        NamedCliTest.Out w = launch(d, "online", "--program", PROG + ":plain", "--seed", "1", "--spec", "spec.jsonl",
                "--witness", "w.txt", "--assertions-as-err");
        expect(1, w, "online reports the err execution");
        assertTrue(w.stdout().contains("verdict:    reports"), w.stdout());
        assertTrue(Files.readString(d.resolve("w.txt")).contains("ERROR(b chose 2)"),
                Files.readString(d.resolve("w.txt")));
    }

    @Test
    void failedCheckBeforeAnyEvent_storesAnErrorGraph() throws Exception {
        Path d = NamedCliTest.freshDir("early-graphs");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":early", "--seed", "1", "--out", "s.jsonl",
                "--graphs", "store.jsonl", "--assertions-as-err");
        expect(1, o, "early with graphs");
        List<String> store = lines(d.resolve("store.jsonl"));
        String err = store.stream().filter(l -> l.contains("\"ERROR\"")).findFirst()
                .orElseThrow(() -> new AssertionError(String.join("\n", store)));
        Files.writeString(d.resolve("g.json"), err + "\n", StandardCharsets.UTF_8);
        NamedCliTest.Out r = launch(d, "replay", "--graph", "g.json", "--allow-source-change");
        expect(0, r, "replays");
    }

    /**
     * An export with {@code err} lines is not a specification: {@code online --spec} refuses it at load (exit 2), as a
     * failed pairing check (C19) and, without the pairing check, by the reader, in the same words.
     */
    @Test
    void anExportWithErr_isRefusedAsASpecification() throws Exception {
        Path d = NamedCliTest.freshDir("c19");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":plain", "--seed", "1", "--out", "s.jsonl",
                "--assertions-as-err");
        expect(1, o, "export with err");
        assertTrue(lines(d.resolve("s.jsonl")).stream().anyMatch(l -> l.contains("\"err\"")), o.text());
        String words = "has status err (a specification raises no assertion)";
        NamedCliTest.Out p = launch(d, "online", "--program", PROG + ":plain", "--seed", "1", "--spec", "s.jsonl");
        expect(2, p, "the pairing check refuses it");
        assertTrue(p.text().contains("pairing: C19: ") && p.text().contains(words), p.text());
        NamedCliTest.Out r = launch(d, "online", "--program", PROG + ":plain", "--seed", "1", "--spec", "s.jsonl",
                "--no-pairing-check");
        expect(2, r, "the reader refuses it");
        assertTrue(r.text().contains("refused: line ") && r.text().contains(words), r.text());
    }

    @Test
    void staleThreadPastItsBlock_neverCounts() throws Exception {
        Path d = NamedCliTest.freshDir("stale");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":stale", "--seed", "1", "--out", "s.jsonl",
                "--assertions-as-err");
        expect(0, o, "no execution has a failed assertion");
        assertFalse(o.stdout().contains("assertions:"), o.stdout());
        List<String> s = lines(d.resolve("s.jsonl"));
        assertTrue(s.size() > 1 && s.stream().skip(1).allMatch(l -> l.contains("\"d\":\"blocked\"")
                && !l.contains("\"err\"")), String.join("\n", s));
    }

    @Test
    void refusedRecording_isNotCounted() throws Exception {
        Path d = NamedCliTest.freshDir("norole");
        NamedCliTest.Out o = launch(d, "export", "--program", PROG + ":norole", "--strategy", "mp-random",
                "--iterations", "20", "--seed", "1", "--out", "s.jsonl", "--assertions-as-err");
        assertTrue(o.stdout().contains("FAILED:") && o.stdout().contains("never spawned"), o.stdout());
        assertFalse(o.stdout().contains("assertions:"), o.stdout());
    }
}
