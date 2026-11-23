package org.mpi_sws.jmc.jmtref;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The relation between valid executions and stage states, on the program whose valid execution
 * needs two reads in one stage and on randomly generated programs.
 */
class StageStateTest {

  private static final String BATCH =
      "Java batch\n"
          + "{ x = 0; y = 0; 0:X=x; 0:Y=y; 1:X=x; 1:Y=y; }\n"
          + "Thread0 { int a = X.get(); int b = X.get(); if (a == b) { Y.set(1); } }\n"
          + "Thread1 { int c = Y.get(); if (c == 1) { X.set(1); } }\n"
          + "exists (0:a=1 /\\ 0:b=1 /\\ 1:c=1)";

  private static Exec batchTarget(List<Exec> all) {
    Program p = Litmus.parse(BATCH);
    return all.stream()
        .filter(e -> p.condition().eval(e::register, 4) != 0)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void twoReadsMustBeCommittedTogether() {
    List<Exec> all = Executions.enumerate(Litmus.parse(BATCH), 4);
    Exec target = batchTarget(all);
    assertTrue(new Justifier(all).isValid(target));
    assertTrue(new Justifier(all, Justifier.Batches.SINGLE_WRITES).isValid(target));
    assertFalse(new Justifier(all, Justifier.Batches.SINGLE_ACTIONS).isValid(target));
  }

  @Test
  void statementsHoldOnTheBatchProgram() {
    TheoremCheck.Outcome o = TheoremCheck.check(Litmus.parse(BATCH), 4, 1_000_000);
    assertTrue(o.complete());
    assertEquals(List.of(), o.violations());
  }

  private static final String VOLATILE =
      "Java volatile\n"
          + "{ x = 0; y = 0; v = 0; 0:X=x; 0:V=v; 1:V=v; 1:Y=y; 2:Y=y; 2:X=x; 3:V=v; }\n"
          + "Thread0 { int a = X.get(); if (a == 1) { V.setVolatile(1); } }\n"
          + "Thread1 { int s = V.getVolatile(); Y.set(1); }\n"
          + "Thread2 { int t = Y.get(); X.set(t); }\n"
          + "Thread3 { V.setVolatile(2); }\n"
          + "exists (0:a=1 /\\ 1:s=2 /\\ 2:t=1)";

  @Test
  void statementsHoldOnTheProgramWhoseValidityDependsOnTheSynchronizationOrder() {
    TheoremCheck.Outcome o = TheoremCheck.check(Litmus.parse(VOLATILE), 4, 2_000_000);
    assertTrue(o.complete());
    assertTrue(o.valid() < o.executions(), "the program has an invalid execution");
    assertEquals(List.of(), o.violations());
  }

  @Test
  void leavingOutAConditionIsDetected() {
    for (String condition : List.of("I1", "F4", "F5", "F7")) {
      int violated = 0;
      for (long seed = 1000; seed < 1100; seed++) {
        Program p = RandomPrograms.generate(seed, 6);
        violated += TheoremCheck.check(p, 4, 20_000, condition).violations().isEmpty() ? 0 : 1;
      }
      assertTrue(violated > 0, "no violation without " + condition);
    }
  }

  private static final String SOURCE_OUTSIDE =
      "Java source-outside\n"
          + "{ x = 0; y = 0; q = 0; 0:X=x; 0:Y=y; 0:Q=q; 1:X=x; 2:Q=q; 2:Y=y; }\n"
          + "Thread0 { int c = Y.get(); if (c == 0) { X.set(1); } int a = X.get(); Q.set(a); }\n"
          + "Thread1 { X.set(2); }\n"
          + "Thread2 { int d = Q.get(); if (d == 2) { Y.set(1); } }\n"
          + "exists (0:c=1 /\\ 0:a=2 /\\ 2:d=2)";

  private static final String FROZEN_EDGE =
      "Java frozen-edge\n"
          + "{ v = 0; x = 0; q = 0; 0:V=v; 1:V=v; 1:Q=q; 1:X=x; 2:X=x; 2:Q=q; }\n"
          + "Thread0 { V.setVolatile(1); }\n"
          + "Thread1 { int s = V.getVolatile(); int p = Q.get(); if (s == 1) { X.set(1); } else { X.set(p); } }\n"
          + "Thread2 { int t = X.get(); Q.set(t); }\n"
          + "exists (1:s=0 /\\ 1:p=1 /\\ 2:t=1)";

  private static boolean detected(String program, String condition) {
    TheoremCheck.Outcome o = TheoremCheck.check(Litmus.parse(program), 4, 1_000_000, condition);
    assertTrue(o.complete());
    return !o.violations().isEmpty();
  }

  /**
   * In the first program a read can be committed early only while it reads from a write of its
   * own thread that the target execution does not contain. In the second, a write can be
   * committed only in an execution whose synchronization order the target execution reverses.
   */
  @Test
  void conditionsOnTheSourceAndOnFrozenEdgesAreNeeded() {
    assertFalse(detected(SOURCE_OUTSIDE, null));
    assertTrue(detected(SOURCE_OUTSIDE, "I2"));
    assertFalse(detected(FROZEN_EDGE, null));
    assertTrue(detected(FROZEN_EDGE, "I3"));
    assertTrue(detected(FROZEN_EDGE, "F8"));
  }

  @Test
  void statementsHoldOnRandomPrograms() {
    int complete = 0;
    for (long seed = 1; seed <= 300; seed++) {
      TheoremCheck.Outcome o = TheoremCheck.check(RandomPrograms.generate(seed, 5), 4, 20_000);
      assertEquals(List.of(), o.violations(), "seed " + seed);
      complete += o.complete() ? 1 : 0;
    }
    assertTrue(complete >= 150, "complete searches: " + complete);
  }

  private static final String OWN_WRITE =
      "Java own-write\n"
          + "{ x = 0; 0:X=x; 1:X=x; }\n"
          + "Thread0 { X.set(1); int a = X.get(); }\n"
          + "Thread1 { X.set(2); }\n"
          + "exists (0:a=2)";

  /**
   * The set of reachable stage states is not closed under removing a committed write that no
   * committed read reads from. In the target execution the read reads the write of the other
   * thread, and the state with all actions committed is reachable. The write of the read's own
   * thread is the only happens-before-earlier write the read can be committed with, so no
   * reachable state has the read committed and that write not committed, although the target
   * execution with only the initialization event, the other write and the read committed
   * satisfies (I1) to (I3).
   */
  @Test
  void aCommittedWriteThatNoReadUsesCannotAlwaysBeRemoved() {
    Program p = Litmus.parse(OWN_WRITE);
    List<Exec> all = Executions.enumerate(p, 4);
    Exec target =
        all.stream().filter(e -> p.condition().eval(e::register, 4) != 0).findFirst().orElseThrow();
    long read = target.reads;
    long own = 0;
    for (long m = target.writes & ~1L & ~target.reads; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      if (target.value[target.eventOf[k]] == 1) {
        own = 1L << k;
      }
    }
    assertEquals(1, Long.bitCount(read));
    assertEquals(1, Long.bitCount(own));
    StageSearch search = new StageSearch(all, 1_000_000);
    assertTrue(search.run());
    int index = all.indexOf(target);
    assertTrue(
        search.reachable().stream()
            .anyMatch(s -> s.exec() == index && search.isAccepting(s) && s.before() == s.commit()));
    for (StageSearch.State s : search.reachable()) {
      assertTrue((s.commit() & read) == 0 || (s.commit() & own) != 0, s.toString());
    }
  }
}
