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
 * <p>A <em>lazy state</em> is a stage state whose two commit sets are equal. A <em>lazy step</em>
 * chooses a batch of reads outside the commit set and an execution in which exactly these reads
 * become unjustified. It commits the sources of the batch in the old and in the new execution,
 * then the batch, then changes the execution: three steps of stage states. Nothing else is ever
 * committed.
 *
 * <p>The experiment compares the executions of the lazy states reachable from the initial states
 * with the valid executions of the reference search.
 */
public final class LazyCheck {

  private LazyCheck() {}

  private static final int BATCH = Integer.getInteger("jmtref.batch", 2);

  private static List<Integer> with(List<Integer> frozen, int[] more) {
    TreeSet<Integer> out = new TreeSet<>(frozen);
    for (int edge : more) {
      out.add(edge);
    }
    return List.copyOf(out);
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

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states] ["volatile"]}. */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    boolean mostlyVolatile = args.length > 4 && args[4].equals("volatile");
    String[] group = {"without synchronization actions", "with synchronization actions"};
    int[] complete = new int[2];
    long[] valid = new long[2];
    long[] lazyExecutions = new long[2];
    long[] validNotLazy = new long[2];
    long[] lazyNotValid = new long[2];
    long[] stageStates = new long[2];
    long[] lazyStates = new long[2];
    long[] lazyStatesWithFrozen = new long[2];
    List<String> examples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      Program program = RandomPrograms.generate(seed, maxAccesses, mostlyVolatile);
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
      Set<StageSearch.State> seen = new HashSet<>();
      ArrayDeque<StageSearch.State> todo = new ArrayDeque<>();
      for (int j = 0; j < all.size(); j++) {
        StageSearch.State s = new StageSearch.State(j, 1L, 1L, List.of());
        if (search.isStage(s) && seen.add(s)) {
          todo.add(s);
        }
      }
      while (!todo.isEmpty()) {
        StageSearch.State s = todo.poll();
        Exec e = all.get(s.exec());
        long k = s.commit();
        for (long batch : batches(e.reads & ~k)) {
          for (int i = 0; i < all.size(); i++) {
            Exec next = all.get(i);
            if (next.unjustified != (e.unjustified | batch) || (batch & ~next.actions) != 0) {
              continue;
            }
            long sources = 0;
            for (long m = batch; m != 0; m &= m - 1) {
              int r = Long.numberOfTrailingZeros(m);
              sources |= 1L << e.source[e.eventOf[r]];
              sources |= 1L << next.source[next.eventOf[r]];
            }
            if ((sources & ~e.actions) != 0) {
              continue;
            }
            long k1 = k | sources;
            long k2 = k1 | batch;
            StageSearch.State a =
                new StageSearch.State(s.exec(), k, k1, with(s.frozen(), e.frozen(k1)));
            StageSearch.State b =
                new StageSearch.State(s.exec(), k1, k2, with(a.frozen(), e.frozen(k2)));
            StageSearch.State c =
                new StageSearch.State(i, k2, k2, with(b.frozen(), next.frozen(k2)));
            if (search.isStep(s, a) && search.isStep(a, b) && search.isStep(b, c)
                && seen.add(c)) {
              todo.add(c);
            }
          }
        }
      }
      lazyStates[g] += seen.size();
      boolean[] isLazy = new boolean[all.size()];
      for (StageSearch.State s : seen) {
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
    }
    System.out.println("differences: " + examples);
  }
}
