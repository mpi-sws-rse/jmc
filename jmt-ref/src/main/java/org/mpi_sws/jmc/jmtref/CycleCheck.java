package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.List;

/**
 * Experiment: which valid executions have a cycle of program order and reads-from, and whether
 * every execution without such a cycle is valid.
 *
 * <p>An execution is valid if it is the execution of a reachable stage state. Two relations are
 * tested for cycles: program order with reads-from, and happens-before with reads-from. The
 * second contains the first.
 */
public final class CycleCheck {

  private CycleCheck() {}

  /**
   * Whether the union of reads-from with program order (or, if {@code withHb}, with
   * happens-before) is acyclic on the events of {@code e}.
   */
  static boolean isAcyclic(Exec e, boolean withHb) {
    int n = e.size;
    long[] succ = new long[n];
    for (int x = 0; x < n; x++) {
      for (int y = 1; y < n; y++) {
        if (x == y) {
          continue;
        }
        boolean po = x == 0 || (e.tid[x] == e.tid[y] && x < y);
        boolean hb = (e.hb[x] & (1L << e.keyOf[y])) != 0;
        boolean rf = e.source[y] == e.keyOf[x];
        if (rf || (withHb ? hb : po)) {
          succ[x] |= 1L << y;
        }
      }
    }
    // Remove events without predecessors among the remaining events until none is left.
    long left = (n == 64) ? -1L : (1L << n) - 1;
    boolean progress = true;
    while (left != 0 && progress) {
      progress = false;
      for (long m = left; m != 0; m &= m - 1) {
        int y = Long.numberOfTrailingZeros(m);
        boolean hasPred = false;
        for (long q = left; q != 0 && !hasPred; q &= q - 1) {
          hasPred = (succ[Long.numberOfTrailingZeros(q)] & (1L << y)) != 0;
        }
        if (!hasPred) {
          left &= ~(1L << y);
          progress = true;
        }
      }
    }
    return left == 0;
  }

  /**
   * Whether the acyclic execution {@code e} has a read {@code r} and a write {@code w} of another
   * thread such that {@code r} is before {@code w} in the transitive closure of program order
   * and reads-from, and some execution of the program has the key of {@code r} read from the
   * key of {@code w}. {@code readable[k]} holds the keys that the key {@code k} reads from in
   * some execution.
   */
  static boolean hasLoadBufferingRace(Exec e, long[] readable) {
    int n = e.size;
    long[] reach = new long[n];
    for (int x = 1; x < n; x++) {
      for (int y = 1; y < n; y++) {
        if (x != y && ((e.tid[x] == e.tid[y] && x < y) || e.source[y] == e.keyOf[x])) {
          reach[x] |= 1L << y;
        }
      }
    }
    for (int round = 0; round < n; round++) {
      for (int x = 1; x < n; x++) {
        for (long m = reach[x]; m != 0; m &= m - 1) {
          reach[x] |= reach[Long.numberOfTrailingZeros(m)];
        }
      }
    }
    for (int r = 1; r < n; r++) {
      if ((e.reads & (1L << e.keyOf[r])) == 0) {
        continue;
      }
      for (long m = reach[r]; m != 0; m &= m - 1) {
        int w = Long.numberOfTrailingZeros(m);
        if (e.tid[w] != e.tid[r] && (readable[e.keyOf[r]] & (1L << e.keyOf[w])) != 0) {
          return true;
        }
      }
    }
    return false;
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states] ["volatile"]}. */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    boolean mostlyVolatile = args.length > 4 && args[4].equals("volatile");
    // Index 0: programs without synchronization actions; index 1: the others.
    String[] group = {"without synchronization actions", "with synchronization actions"};
    int[] complete = new int[2];
    long[] executions = new long[2];
    long[] valid = new long[2];
    long[] wellBehaved = new long[2];
    long[] validPoCyclic = new long[2];
    long[] validHbCyclic = new long[2];
    long[] poAcyclicInvalid = new long[2];
    long[] hbAcyclicInvalid = new long[2];
    int[] programsWithCyclicValid = new int[2];
    long[] validNotOneKey = new long[2];
    List<String> batchExamples = new ArrayList<>();
    int[] programsWithRace = new int[2];
    int[] cyclicWithoutRace = new int[2];
    List<String> raceExamples = new ArrayList<>();
    List<String> poExamples = new ArrayList<>();
    List<String> hbExamples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      Program program = RandomPrograms.generate(seed, maxAccesses, mostlyVolatile);
      List<Exec> all = Executions.enumerate(program, 4);
      StageSearch search = new StageSearch(all, maxStates);
      if (!search.run()) {
        continue;
      }
      boolean[] isValid = new boolean[all.size()];
      for (StageSearch.State s : search.reachable()) {
        isValid[s.exec()] = true;
      }
      // The executions of the states reachable by steps that commit at most one key.
      boolean[] oneKey = new boolean[all.size()];
      java.util.Set<StageSearch.State> seen = new java.util.HashSet<>();
      java.util.ArrayDeque<StageSearch.State> todo = new java.util.ArrayDeque<>();
      for (StageSearch.State s : search.reachable()) {
        if (s.commit() == 1L && s.before() == 1L && s.frozen().isEmpty() && seen.add(s)) {
          todo.add(s);
        }
      }
      while (!todo.isEmpty()) {
        StageSearch.State s = todo.poll();
        oneKey[s.exec()] = true;
        for (StageSearch.State t : search.successors(s)) {
          if (Long.bitCount(t.commit() & ~s.commit()) <= 1 && seen.add(t)) {
            todo.add(t);
          }
        }
      }
      boolean sync = false;
      for (Exec e : all) {
        for (long[] rel : new long[][] {e.so, e.sw}) {
          for (long m : rel) {
            sync |= m != 0;
          }
        }
      }
      int g = sync ? 1 : 0;
      complete[g]++;
      long[] readable = new long[64];
      for (Exec e : all) {
        for (int x = 1; x < e.size; x++) {
          if (e.source[x] >= 0) {
            readable[e.keyOf[x]] |= 1L << e.source[x];
          }
        }
      }
      boolean race = false;
      for (Exec e : all) {
        race |= isAcyclic(e, false) && hasLoadBufferingRace(e, readable);
      }
      boolean cyclicValid = false;
      for (int j = 0; j < all.size(); j++) {
        Exec e = all.get(j);
        boolean po = isAcyclic(e, false);
        boolean hb = isAcyclic(e, true);
        executions[g]++;
        if (e.isWellBehaved()) {
          wellBehaved[g]++;
        }
        if (isValid[j] && !oneKey[j]) {
          validNotOneKey[g]++;
          if (batchExamples.size() < 10) {
            batchExamples.add("seed " + seed + " execution " + j);
          }
        }
        if (isValid[j]) {
          valid[g]++;
          if (!po) {
            validPoCyclic[g]++;
            cyclicValid = true;
          }
          if (!hb) {
            validHbCyclic[g]++;
          }
        } else {
          if (po) {
            poAcyclicInvalid[g]++;
            if (poExamples.size() < 10) {
              poExamples.add("seed " + seed + " execution " + j);
            }
          }
          if (hb) {
            hbAcyclicInvalid[g]++;
            if (hbExamples.size() < 10) {
              hbExamples.add("seed " + seed + " execution " + j);
            }
          }
        }
      }
      if (cyclicValid) {
        programsWithCyclicValid[g]++;
      }
      if (race) {
        programsWithRace[g]++;
      }
      if (cyclicValid && !race) {
        cyclicWithoutRace[g]++;
        if (raceExamples.size() < 10) {
          raceExamples.add("seed " + seed);
        }
      }
    }
    for (int g = 0; g < 2; g++) {
      System.out.println("programs " + group[g] + ", search complete: " + complete[g]);
      System.out.println("  executions: " + executions[g]);
      System.out.println("  well-behaved: " + wellBehaved[g]);
      System.out.println("  valid: " + valid[g]);
      System.out.println("  valid with a cycle of program order and reads-from: "
          + validPoCyclic[g] + " (programs: " + programsWithCyclicValid[g] + ")");
      System.out.println("  valid with a cycle of happens-before and reads-from: "
          + validHbCyclic[g]);
      System.out.println("  valid, not reachable by steps that commit one key: "
          + validNotOneKey[g]);
      System.out.println("  programs with a load-buffering race in an acyclic execution: "
          + programsWithRace[g]);
      System.out.println("  programs with a cyclic valid execution and no such race: "
          + cyclicWithoutRace[g]);
      System.out.println("  not valid, no cycle of program order and reads-from: "
          + poAcyclicInvalid[g]);
      System.out.println("  not valid, no cycle of happens-before and reads-from: "
          + hbAcyclicInvalid[g]);
    }
    System.out.println("valid, not reachable by steps that commit one key: " + batchExamples);
    System.out.println("cyclic valid execution, no load-buffering race: " + raceExamples);
    System.out.println("not valid, no cycle of program order and reads-from: " + poExamples);
    System.out.println("not valid, no cycle of happens-before and reads-from: " + hbExamples);
  }
}
