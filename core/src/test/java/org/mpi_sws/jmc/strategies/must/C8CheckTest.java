package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bounded next-action check (DESIGN-A.md 4.6 and 10.3, commit 8). The expected results are the thresholds of {@link
 * C8Programs}, by hand; the report, the failures and the numbers are compared with {@link C8Oracle}.
 */
@Timeout(value = 900, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C8CheckTest {

    private static void all(String... programs) throws Exception {
        List<String> names = new ArrayList<>();
        for (String p : programs) {
            names.addAll(C8Jvm.all(p));
        }
        C8Jvm.expect(names);
    }

    private static void group(String group) throws Exception {
        all(C8Programs.group(group).toArray(new String[0]));
    }

    @Test
    void row1CounterAssert() throws Exception {
        all("table/counter-assert");
    }

    @Test
    void row2AckMod2() throws Exception {
        all("table/ack-mod-2");
    }

    @Test
    void row3OnlyTheDeclarationsDiffer() throws Exception {
        all("table/declares-idle-idle-x");
    }

    @Test
    void row4MainChooses() throws Exception {
        all("table/main-chooses");
    }

    @Test
    void row5MainDeclaresAfterSpawn() throws Exception {
        all("table/main-declares-after-spawn");
    }

    @Test
    void row6FullyDeclared() throws Exception {
        all("table/fully-declared", "table/declared-counter");
    }

    @Test
    void row7OnlyTableTwo() throws Exception {
        all("table/row7");
    }

    @Test
    void row8SameStateOtherMessage() throws Exception {
        all("table/row8");
    }

    @Test
    void row9FailureDoesNotEndTheCheck() throws Exception {
        all("table/row9");
    }

    @Test
    void row10FailureWithoutInconsistency() throws Exception {
        all("table/row10");
    }

    @Test
    void row11Time() throws Exception {
        all("table/row11");
    }

    @Test
    void row12Budget() throws Exception {
        all("table/row12");
    }

    @Test
    void row13TwoProcessesWithOneState() throws Exception {
        all("table/row13");
    }

    @Test
    void row14ClassesOfFailures() throws Exception {
        all("table/row14", "table/row14-subclass");
    }

    @Test
    void row15FailureInTheFirstSegment() throws Exception {
        all("table/row15");
    }

    @Test
    void row16OnlyTableOne() throws Exception {
        all("table/row16");
    }

    /** O-D is violated, and no execution shows it: the text claims neither O-D nor safety. */
    @Test
    void row17ViolationThatNoBoundReports() throws Exception {
        all("table/row17");
    }

    /** All rows without the debug checks. */
    @Test
    void rowsWithoutDebugChecks() throws Exception {
        List<String> names = new ArrayList<>();
        for (String p : C8Programs.group("table")) {
            names.addAll(C8Jvm.all(p));
        }
        C8Jvm.expectOff(names);
    }

    /** The column "normal mode" of the table: the same programs in a cutoff run. */
    @Test
    void normalModeOfTheRows() throws Exception {
        List<String> names = new ArrayList<>();
        for (String p : C8Programs.normalNames()) {
            for (String m : C5Cases.MODELS) {
                for (C6Oracle.Mode k : C6Oracle.Mode.values()) {
                    names.add(String.join("/", "c8", p, m, k.name()));
                }
            }
        }
        C6Jvm.expect(names);
    }

    /** Each two of the seven ends, with one declaration. */
    @Test
    void differentEnds() throws Exception {
        C8Jvm.expect(C8Jvm.some(C8Programs.group("ends")));
    }

    @Test
    void differentEndsAndDeclarations() throws Exception {
        C8Jvm.expect(C8Jvm.some(C8Programs.group("both")));
    }

    /** One end, two declarations. */
    @Test
    void differentDeclarations() throws Exception {
        C8Jvm.expect(C8Jvm.some(C8Programs.group("declaration")));
    }

    /** One end, a declaration and none. */
    @Test
    void declaredAndUndeclared() throws Exception {
        C8Jvm.expect(C8Jvm.some(C8Programs.group("undeclared")));
    }

    @Test
    void equalSegments() throws Exception {
        C8Jvm.expect(C8Jvm.some(C8Programs.group("same")));
    }

    @Test
    void valueDestinationAndBoundOfTheEnd() throws Exception {
        group("parts");
    }

    @Test
    void firstActionAfterTheDeclaration() throws Exception {
        C8Jvm.expect(C8Jvm.some(C8Programs.group("first")));
    }

    /** An inconsistency that needs B + 1 events is not reported at B, and the output says so. */
    @Test
    void limitOfTheCheck() throws Exception {
        group("limit");
    }

    @Test
    void processOfTheKey() throws Exception {
        group("process");
    }

    @Test
    void consistentPrograms() throws Exception {
        group("consistent");
    }

    /** Violations of O-D, or an error that a cutoff run misses, about which the check says nothing. */
    @Test
    void whatIsNotReported() throws Exception {
        group("unreported");
    }

    @Test
    void failureThatIsFoundFirst() throws Exception {
        group("failure");
    }

    @Test
    void truncatedSegments() throws Exception {
        group("truncated");
    }

    /** Finite programs that declare one of two states without a rule, against the oracle. */
    @Test
    void randomProgramsAsyn() throws Exception {
        C8Jvm.expect(C8Jvm.random(CommunicationModel.ASYN, 160));
        C8Jvm.expectOff(C8Jvm.random(CommunicationModel.ASYN, 40));
    }

    @Test
    void randomProgramsP2p() throws Exception {
        C8Jvm.expect(C8Jvm.random(CommunicationModel.P2P, 160));
        C8Jvm.expectOff(C8Jvm.random(CommunicationModel.P2P, 40));
    }

    /** A segment that ended in another way than in the guide: DRIFT, no entry, and it is not truncated. */
    @Test
    void driftInAGuide() throws Exception {
        group("drift");
    }

    @Test
    void impurePrograms() throws Exception {
        group("impure");
    }

    /**
     * Time-dependent, the only test of this class that is: a run ends soon after its limit (DESIGN-A.md 4.2), for
     * the limit of an iteration, in the program and in a value, and for that of the whole run. The other tests demand
     * the reason TIME and the end of the JVM, not a duration.
     */
    @Test
    void timeLimitsAreKept() throws Exception {
        C8Jvm.expectInTime(List.of("impure/endless-in-a-guide@ASYN@DECLARED@2", "bomb/consistent/LOOP/1",
                "jvm/total-limit"));
    }

    /** 10.3, the list of Astra: with an agent nothing is concluded, and the other reasons stay their own. */
    @Test
    void javaAgent() throws Exception {
        List<String> names = new ArrayList<>();
        for (String p : List.of("table/fully-declared", "table/row8", "table/row9", "table/row10", "table/row11",
                "table/row12", "table/main-chooses")) {
            names.add(p + "@ASYN@DECLARED@3");
        }
        C8Jvm.expectAgent(names);
    }

    /** The two programs of the review of commit 8 without value equality, and with a checkpoint in {@code finally}. */
    @Test
    void messagesWithoutEquality() throws Exception {
        all("review/message-without-equals", "review/message-without-equals-in-a-loop",
                "review/message-without-equals-after-a-state");
    }

    @Test
    void checkpointInFinallyAfterAThrow() throws Exception {
        all("review/checkpoint-in-finally");
    }

    /**
     * The entries of the rows 2, 3, 8 and 16 differ only in a message or a declared state, which are not shown; the
     * text must still have two different entries, and it must say that O-D is violated under the premises.
     */
    @Test
    void entriesThatDifferInAValueOnly() throws Exception {
        for (String c : List.of("table/ack-mod-2@ASYN@DECLARED@3", "table/declares-idle-idle-x@ASYN@DECLARED@4",
                "table/row8@ASYN@DECLARED@1", "table/row16@ASYN@DECLARED@2")) {
            List<String> entries = C8Jvm.lines(c, "segment:");
            assertEquals(2, entries.size(), c + entries);
            assertNotEquals(entries.get(0), entries.get(1), c);
            assertEquals(entries.get(0).replaceAll("v\\d+|NONE", ""), entries.get(1).replaceAll("v\\d+|NONE", ""), c);
            assertEquals(1, C8Jvm.lines(c, "two compared entries differ. If (A-det)").size(), c);
        }
    }

    /** Different states, answers and messages with one hash code. */
    @Test
    void equalHashCodes() throws Exception {
        for (List<?> l : List.of(List.of(C8Programs.AA, C8Programs.BB), List.of(C5Program.state("Aa"),
                C5Program.state("BB")))) {
            ValueKey one = ValueKey.of(l.get(0));
            ValueKey two = ValueKey.of(l.get(1));
            assertEquals(one.hashCode(), two.hashCode());
            assertNotEquals(one, two);
        }
        assertEquals(List.of(0, 31).hashCode(), List.of(1, 0).hashCode());
        group("collision");
    }

    /** The process ends with the code of the outcome, and at once: neither a hook nor the caller goes on. */
    @Test
    void exitCodeOfTheProcess() throws Exception {
        for (Object[] c : new Object[][] {{"table/fully-declared/3", C8Adapter.Kind.NONE_FOUND, "at most 3 events"},
                {"table/row10/2", C8Adapter.Kind.NONE_FOUND, "failures were seen; this check gives no verdict"},
                {"table/row8/2", C8Adapter.Kind.INCONSISTENT, ""},
                {"table/row9/1", C8Adapter.Kind.INCONSISTENT, "failures were seen; this check gives no verdict"},
                {"table/main-chooses/2", C8Adapter.Kind.INCOMPLETE, "check incomplete: REFUSED"},
                {"table/row11/2", C8Adapter.Kind.INCOMPLETE, "check incomplete: TIME"},
                {"table/row12/4", C8Adapter.Kind.INCOMPLETE, "check incomplete: BUDGET"}}) {
            C8Adapter.Kind kind = (C8Adapter.Kind) c[1];
            String bound = ((String) c[0]).substring(((String) c[0]).lastIndexOf('/') + 1);
            List<String> lines = C8Jvm.halts("halt/check/" + c[0], C8Adapter.exitCode(kind),
                    "DECLARATION-CHECK outcome=" + kind + " bound=" + bound + " ");
            assertTrue(String.join(" ", lines).contains((String) c[2]), c[0] + ": " + lines);
        }
        C8Jvm.halts("halt/run/table/fully-declared", 0, "CUTOFF-RESULT verdict=SAFE ");
        C8Jvm.halts("halt/run/table/row9", 10, "CUTOFF-RESULT verdict=UNSAFE ");
        C8Jvm.halts("halt/run/table/main-chooses", 20, "CUTOFF-RESULT verdict=UNKNOWN ");
    }

    /** 4.6, step 5, exempts exactly the last segment of a failed process. With and without debug checks. */
    @Test
    void unknownSegmentsAfterAFailure() throws Exception {
        List<String> names = List.of("damage/nothing", "damage/failed-at-the-start", "damage/failed-later",
                "damage/ended-while-another-failed", "damage/open-segment");
        C8Jvm.expect(names);
        C8Jvm.expectOff(names);
    }

    @Test
    void limitOfTheWholeRun() throws Exception {
        C8Jvm.expect(List.of("jvm/total-limit"));
    }

    private static int number(String shown, String name) {
        Matcher m = Pattern.compile(name + "=(\\d+)").matcher(shown);
        assertTrue(m.find(), shown);
        return Integer.parseInt(m.group(1));
    }

    private static void bombs(C5Probe.Mode mode, int most) throws Exception {
        List<String> names = new ArrayList<>();
        for (String program : List.of("consistent", "mod2")) {
            String shown = C8Jvm.shown("bomb/" + program + "/THROW/0");
            int all = number(shown, "calls");
            Matcher m = Pattern.compile("table=\\[([\\d,]+)]").matcher(shown);
            assertTrue(m.find(), "no call by way of the tables: " + shown);
            List<Integer> table = Arrays.stream(m.group(1).split(",")).map(Integer::valueOf).toList();
            Set<Integer> at = new TreeSet<>();
            for (int i = 0; i < most; i++) {
                at.add(table.get(i * table.size() / most));
                at.add(1 + i * all / most);
            }
            at.add(table.get(table.size() - 1));
            at.add(all);
            at.forEach(k -> names.add("bomb/" + program + "/" + mode + "/" + k));
        }
        C8Jvm.expect(names);
    }

    /** {@code equals}, {@code hashCode} and the traversal of messages and states, also in a use of the tables. */
    @Test
    void valueThatThrows() throws Exception {
        bombs(C5Probe.Mode.THROW, 25);
    }

    @Test
    void valueThatCallsJmc() throws Exception {
        bombs(C5Probe.Mode.CALL, 25);
    }

    @Test
    void valueThatNeverReturns() throws Exception {
        bombs(C5Probe.Mode.LOOP, 4);
    }

    @Test
    void latchDuringTheComparison() throws Exception {
        bombs(C5Probe.Mode.LATCH, 25);
    }

    /** A verdict latched before or after each call of the engine: also between confirmation, publication and resume. */
    @Test
    void latchBetweenTheSteps() throws Exception {
        List<String> names = new ArrayList<>();
        for (String program : List.of("failure/then-end", "table/row10", "table/row15")) {
            String start = "latch/" + program + "/";
            String shown = C8Jvm.shown(start + "before/0/clean");
            int calls = number(shown, "calls");
            int decided = number(shown, "decided");
            int next = number(shown, "next");
            boolean report = shown.contains("INCONSISTENT");
            for (int k = 1; k <= calls; k++) {
                // Without a report the result is decided after the last selection; from there on both are right.
                names.add(start + "before/" + k + "/" + (report ? k <= decided ? "latched" : "clean" : k <= next
                        ? "latched" : "either"));
                names.add(start + "after/" + k + "/" + (report ? k < decided ? "latched" : "clean" : k < next
                        ? "latched" : "either"));
            }
        }
        C8Jvm.expect(names);
    }

    @Test
    void exitCodes() {
        assertEquals(3, C8Adapter.exitCodes().size());
        for (C8Adapter.Kind k : C8Adapter.Kind.values()) {
            assertTrue(C8Adapter.exitCodes().contains(C8Adapter.exitCode(k)));
        }
        assertTrue(Collections.disjoint(C8Adapter.exitCodes(), C8Child.OTHER_CODES), "" + C8Adapter.exitCodes());
    }

    /**
     * A cutoff run before and after a check in one JVM: verdict, counts and executions. One run is allowed for each
     * copy of the classes of JMC, so each run has its own copy; what they share is the JVM.
     */
    @Test
    void normalRunBeforeAndAfterACheck() throws Exception {
        C8Jvm.expect(List.of("jvm/same/table/ack-mod-2", "jvm/same/table/row9", "jvm/same/table/counter-assert"));
    }

    /** 4.6, step 5: only a process that has failed may have an unknown last segment. With and without debug checks. */
    @Test
    void unknownSegmentOfAnEndedProcess() throws Exception {
        List<String> names = List.of("jvm/nothing-changed", "jvm/unknown-of-an-ended-process");
        C8Jvm.expect(names);
        C8Jvm.expectOff(names);
    }

    /** With one copy of the classes the second run is refused, whichever comes first (DESIGN-A.md 6). */
    @Test
    void oneRunPerJvm() throws Exception {
        C8Jvm.expect(List.of("jvm/run-then-check", "jvm/check-then-run", "jvm/bad-bound-then-run"));
    }
}
