package org.mpi_sws.jmc.jmtref;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Experiment: lazy stage paths, for programs with or without synchronization actions.
 *
 * <p>A <em>lazy state</em> is an execution with one <em>obligation</em> for each of its
 * unjustified reads (a write, or the initialization event) and a set of frozen edges. Its commit
 * set is the least set that holds the initialization event, the unjustified reads, their
 * obligations, and the source of each of its reads; it stands for the stage state whose two
 * commit sets are this set.
 *
 * <p>A <em>lazy step</em> chooses a batch of reads outside the commit set and an execution in
 * which exactly these reads become unjustified. The obligation of a read of the batch is its
 * source in the old execution. The step commits the sources of the batch in the old and in the
 * new execution (with the sources of their reads, sources first), then the batch, then changes
 * the execution: three steps of stage states if no source is an update of a plain location.
 *
 * <p>The experiment compares the executions of the lazy states reachable from the initial states
 * with the valid executions of the reference search, and counts the candidate predecessors of
 * the reached states that are not reached.
 */
public final class LazyCheck {

  private LazyCheck() {}

  private static final int BATCH = Integer.getInteger("jmtref.batch", 2);

  /** A lazy state; an obligation of the read {@code r} is encoded as {@code 64 * r + write}. */
  record Lazy(int exec, List<Integer> obligations, List<Integer> frozen) {}

  private static List<Integer> with(List<Integer> edges, int[] more) {
    TreeSet<Integer> out = new TreeSet<>(edges);
    for (int edge : more) {
      out.add(edge);
    }
    return List.copyOf(out);
  }

  /** The commit set of a lazy state. */
  static long keys(Exec e, List<Integer> obligations) {
    long k = 1L | e.unjustified;
    for (int o : obligations) {
      k |= 1L << (o % 64);
    }
    return closure(e, k);
  }

  /**
   * The least set that contains {@code k} and the source of each of its reads. Without updates
   * of plain locations this adds the sources of the unjustified reads only; with them, a
   * source or an obligation may be an update, which is a read with a source of its own.
   */
  static long closure(Exec e, long k) {
    while (true) {
      long more = k;
      for (long m = k & e.reads; m != 0; m &= m - 1) {
        more |= 1L << e.source[e.eventOf[Long.numberOfTrailingZeros(m)]];
      }
      if (more == k) {
        return k;
      }
      k = more;
    }
  }

  /** The subsets of {@code keys} with 1 to {@code BATCH} elements, as bit masks. */
  private static List<Long> batches(long keys) {
    List<Long> out = new ArrayList<>();
    for (long sub = keys; sub != 0; sub = (sub - 1) & keys) {
      if (Long.bitCount(sub) <= BATCH) {
        out.add(sub);
      }
    }
    return out;
  }

  /**
   * The lazy state reached from {@code s} by the batch {@code batch} and the execution with
   * index {@code i}, or null if there is no such lazy step.
   */
  static Lazy step(StageSearch search, List<Exec> all, Lazy s, long batch, int i) {
    Exec e = all.get(s.exec());
    Exec next = all.get(i);
    if (next.unjustified != (e.unjustified | batch) || (e.unjustified & batch) != 0
        || (batch & ~e.actions) != 0 || (batch & ~next.actions) != 0) {
      return null;
    }
    long k = keys(e, s.obligations());
    if ((batch & k) != 0) {
      return null;
    }
    TreeSet<Integer> obligations = new TreeSet<>(s.obligations());
    long sources = 0;
    for (long m = batch; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      int old = e.source[e.eventOf[r]];
      obligations.add(64 * r + old);
      sources |= 1L << old;
      sources |= 1L << next.source[next.eventOf[r]];
    }
    if ((sources & ~e.actions) != 0) {
      return null;
    }
    long k1 = closure(e, k | sources);
    long k2 = k1 | batch;
    StageSearch.State a = new StageSearch.State(s.exec(), k, k, s.frozen());
    if (!search.isStage(a)) {
      return null;
    }
    // Commit the new keys of k1 in layers: a read is committed after its source. Without
    // updates of plain locations there is one layer.
    long done = k;
    do {
      long layer = 0;
      for (long m = k1 & ~done; m != 0; m &= m - 1) {
        int x = Long.numberOfTrailingZeros(m);
        if ((e.reads & (1L << x)) == 0 || (done & (1L << e.source[e.eventOf[x]])) != 0) {
          layer |= 1L << x;
        }
      }
      if (layer == 0 && done != k1) {
        return null;
      }
      StageSearch.State a2 =
          new StageSearch.State(
              s.exec(), done, done | layer, with(a.frozen(), e.frozen(done | layer)));
      if (!search.isStep(a, a2)) {
        return null;
      }
      a = a2;
      done |= layer;
    } while (done != k1);
    StageSearch.State b =
        new StageSearch.State(s.exec(), k1, k2, with(a.frozen(), e.frozen(k2)));
    StageSearch.State c = new StageSearch.State(i, k2, k2, with(b.frozen(), next.frozen(k2)));
    if (!search.isStep(a, b) || !search.isStep(b, c)) {
      return null;
    }
    return new Lazy(i, List.copyOf(obligations), c.frozen());
  }

  /**
   * Entry point: {@code <programs> <first seed> [max accesses] [max states] [mode]}, with the
   * modes of {@link RandomPrograms#generate(long, int, String)}.
   */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    String mode = args.length > 4 ? args[4] : null;
    String[] group = {"without synchronization actions", "with synchronization actions"};
    int[] complete = new int[2];
    long[] valid = new long[2];
    long[] lazyExecutions = new long[2];
    long[] validNotLazy = new long[2];
    long[] lazyNotValid = new long[2];
    long[] stageStates = new long[2];
    long[] lazyStates = new long[2];
    long[] lazyStatesWithFrozen = new long[2];
    long[] needParent = new long[2];
    long[] candidates = new long[2];
    long[] unreachedCandidates = new long[2];
    long[] statesWithUnreached = new long[2];
    long[] severalPredecessors = new long[2];
    long[] severalExecutions = new long[2];
    List<String> examples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      Program program = RandomPrograms.generate(seed, maxAccesses, mode);
      List<Exec> all = Executions.enumerate(program, 4);
      StageSearch search = new StageSearch(all, maxStates);
      if (!search.run()) {
        continue;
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
      stageStates[g] += search.reachable().size();
      boolean[] isValid = new boolean[all.size()];
      for (StageSearch.State s : search.reachable()) {
        isValid[s.exec()] = true;
      }
      Set<Lazy> seen = new HashSet<>();
      ArrayDeque<Lazy> todo = new ArrayDeque<>();
      for (int j = 0; j < all.size(); j++) {
        if (all.get(j).unjustified == 0) {
          Lazy s = new Lazy(j, List.of(), List.of());
          seen.add(s);
          todo.add(s);
        }
      }
      while (!todo.isEmpty()) {
        Lazy s = todo.poll();
        Exec e = all.get(s.exec());
        for (long batch : batches(e.reads & ~keys(e, s.obligations()))) {
          for (int i = 0; i < all.size(); i++) {
            Lazy t = step(search, all, s, batch, i);
            if (t != null && seen.add(t)) {
              todo.add(t);
            }
          }
        }
      }
      lazyStates[g] += seen.size();
      // Candidate predecessors of a reached state c: a batch of its unjustified reads, an
      // execution in which the other unjustified reads of c are the unjustified reads, the
      // obligations of c for those, and a subset of the frozen edges of c, with a lazy step to c.
      for (Lazy c : seen) {
        Exec next = all.get(c.exec());
        if (next.unjustified == 0) {
          continue;
        }
        int found = 0;
        int unreached = 0;
        Set<Integer> fromExecutions = new HashSet<>();
        for (long batch : batches(next.unjustified)) {
          List<Integer> fewer = new ArrayList<>();
          for (int o : c.obligations()) {
            if ((batch & (1L << (o / 64))) == 0) {
              fewer.add(o);
            }
          }
          int n = Math.min(c.frozen().size(), 12);
          for (int j = 0; j < all.size(); j++) {
            if (all.get(j).unjustified != (next.unjustified & ~batch)) {
              continue;
            }
            for (int mask = 0; mask < (1 << n); mask++) {
              List<Integer> z = new ArrayList<>();
              for (int i = 0; i < c.frozen().size(); i++) {
                if (i >= 12 || (mask & (1 << i)) != 0) {
                  z.add(c.frozen().get(i));
                }
              }
              Lazy p = new Lazy(j, List.copyOf(fewer), List.copyOf(z));
              if (c.equals(step(search, all, p, batch, c.exec()))) {
                found++;
                if (seen.contains(p)) {
                  fromExecutions.add(j);
                } else {
                  unreached++;
                }
              }
            }
          }
        }
        needParent[g]++;
        candidates[g] += found;
        unreachedCandidates[g] += unreached;
        if (unreached > 0) {
          statesWithUnreached[g]++;
        }
        if (found - unreached > 1) {
          severalPredecessors[g]++;
        }
        if (fromExecutions.size() > 1) {
          severalExecutions[g]++;
        }
      }
      boolean[] isLazy = new boolean[all.size()];
      for (Lazy s : seen) {
        isLazy[s.exec()] = true;
        if (!s.frozen().isEmpty()) {
          lazyStatesWithFrozen[g]++;
        }
      }
      for (int j = 0; j < all.size(); j++) {
        if (isValid[j]) {
          valid[g]++;
        }
        if (isLazy[j]) {
          lazyExecutions[g]++;
        }
        if (isValid[j] != isLazy[j]) {
          if (isValid[j]) {
            validNotLazy[g]++;
          } else {
            lazyNotValid[g]++;
          }
          if (examples.size() < 10) {
            examples.add("seed " + seed + " execution " + j);
          }
        }
      }
    }
    for (int g = 0; g < 2; g++) {
      System.out.println("programs " + group[g] + ", search complete: " + complete[g]);
      System.out.println("  valid executions: " + valid[g]);
      System.out.println("  executions of lazy states: " + lazyExecutions[g]);
      System.out.println("  valid, no lazy state: " + validNotLazy[g]);
      System.out.println("  lazy state, not valid: " + lazyNotValid[g]);
      System.out.println("  reachable stage states: " + stageStates[g]);
      System.out.println("  lazy states: " + lazyStates[g] + ", with frozen edges: "
          + lazyStatesWithFrozen[g]);
      System.out.println("  lazy states with an unjustified read: " + needParent[g]);
      System.out.println("    candidate predecessors: " + candidates[g] + ", not reached: "
          + unreachedCandidates[g] + " (states: " + statesWithUnreached[g] + ")");
      System.out.println("    states with several reached predecessors: "
          + severalPredecessors[g] + ", with predecessors in several executions: "
          + severalExecutions[g]);
    }
    System.out.println("differences: " + examples);
  }
}
