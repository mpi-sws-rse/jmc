package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * An experiment on <em>parent functions</em> for the stage states of {@link StageSearch}.
 *
 * <p>A parent function maps every reachable non-initial stage state to a stage state that has a
 * step to it, using the state alone. An exploration that visits every reachable state once can be
 * built from a parent function whose values are reachable. This class computes, for a program
 * without synchronization actions (so that no edge is ever frozen), all stage states that have a
 * step to a reachable state, and reports how many of them are not reachable and how often two
 * candidate rules choose such a state.
 *
 * <p>Only states {@code (E, C, C)} need a rule. For a state {@code (E, C', C)} with {@code C'}
 * smaller than {@code C}, the state {@code (E, C', C')} has a step to it and is reachable; this is
 * checked. A predecessor of {@code (E, C, C)} is a stage state {@code (E-, C'', C)} in which
 * every read of {@code C''} reads from a write of {@code C''} (a property of all reachable
 * states); its
 * <em>batch</em> is {@code C \ C''}. Predecessors with an empty batch are not considered.
 *
 * <ul>
 *   <li>Rule "write first": if a write that no committed read reads from can be the batch with
 *       {@code E- = E}, take the one with the largest key; otherwise take a predecessor with a
 *       smallest batch.
 *   <li>Rule "sources first": if there is a predecessor with {@code E- ≠ E} (some read of the
 *       batch changes its source), take one with a smallest batch; otherwise take a predecessor
 *       with {@code E- = E} and a smallest batch, the largest key first.
 * </ul>
 */
public final class ParentCheck {

  /** The outcome for one program. */
  public record Outcome(
      boolean applicable,
      int reachable,
      int needRule,
      int withUnreachablePredecessor,
      int factorFailures,
      int writeFirstFailures,
      int sourcesFirstFailures,
      String example) {}

  private ParentCheck() {}

  private static boolean hasSynchronization(List<Exec> all) {
    for (Exec e : all) {
      for (long m = e.actions; m != 0; m &= m - 1) {
        if (e.soOf(Long.numberOfTrailingZeros(m)) != 0) {
          return true;
        }
      }
    }
    return false;
  }

  /** Whether some read in {@code commit} reads in {@code e} from the write with key {@code k}. */
  private static boolean isUsed(Exec e, long commit, int k) {
    for (long m = commit & e.reads; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      if (e.source[e.eventOf[r]] == k) {
        return true;
      }
    }
    return false;
  }

  /**
   * Whether every read committed before the current stage reads from a write committed before
   * the current stage. Every reachable state has this property, by (F7) and (F5); it is not a
   * condition of a stage state.
   */
  private static boolean sourcesClosed(Exec e, StageSearch.State t) {
    for (long m = t.before() & e.reads; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      if ((t.before() & (1L << e.source[e.eventOf[r]])) == 0) {
        return false;
      }
    }
    return true;
  }

  /** Runs the experiment on one program. */
  public static Outcome check(Program program, int omega, int maxStates) {
    List<Exec> all = Executions.enumerate(program, omega);
    StageSearch search = new StageSearch(all, maxStates);
    if (hasSynchronization(all) || !search.run()) {
      return new Outcome(false, 0, 0, 0, 0, 0, 0, null);
    }
    Set<StageSearch.State> reach = search.reachable();
    int needRule = 0;
    int withUnreachable = 0;
    int factorFailures = 0;
    int writeFirstFailures = 0;
    int sourcesFirstFailures = 0;
    String example = null;
    for (StageSearch.State s : reach) {
      if (s.commit() == 1L) {
        continue;
      }
      if (s.before() != s.commit()) {
        StageSearch.State factor =
            new StageSearch.State(s.exec(), s.before(), s.before(), List.of());
        if (!reach.contains(factor) || !search.isStep(factor, s)) {
          factorFailures++;
        }
        continue;
      }
      needRule++;
      List<StageSearch.State> preds = new ArrayList<>();
      for (int j = 0; j < all.size(); j++) {
        long rest = s.commit() & ~1L;
        for (long sub = (rest - 1) & rest; ; sub = (sub - 1) & rest) {
          StageSearch.State t = new StageSearch.State(j, sub | 1L, s.commit(), List.of());
          if (search.isStage(t) && sourcesClosed(all.get(j), t) && search.isStep(t, s)) {
            preds.add(t);
          }
          if (sub == 0) {
            break;
          }
        }
      }
      boolean bad = preds.stream().anyMatch(t -> !reach.contains(t));
      withUnreachable += bad ? 1 : 0;
      Exec e = all.get(s.exec());
      Comparator<StageSearch.State> smallestBatch =
          Comparator.<StageSearch.State>comparingInt(
                  t -> Long.bitCount(s.commit() & ~t.before()))
              .thenComparing(t -> -(s.commit() & ~t.before()))
              .thenComparingInt(StageSearch.State::exec);

      Optional<StageSearch.State> writeFirst =
          preds.stream()
              .filter(t -> t.exec() == s.exec())
              .filter(
                  t -> {
                    long batch = s.commit() & ~t.before();
                    int k = Long.numberOfTrailingZeros(batch);
                    return Long.bitCount(batch) == 1
                        && (e.writes & ~e.reads & batch) != 0
                        && !isUsed(e, s.commit(), k);
                  })
              .min(smallestBatch);
      if (writeFirst.isEmpty()) {
        writeFirst = preds.stream().min(smallestBatch);
      }
      Optional<StageSearch.State> sourcesFirst =
          preds.stream().filter(t -> t.exec() != s.exec()).min(smallestBatch);
      if (sourcesFirst.isEmpty()) {
        sourcesFirst = preds.stream().min(smallestBatch);
      }
      if (writeFirst.isEmpty() || !reach.contains(writeFirst.get())) {
        writeFirstFailures++;
      }
      if (sourcesFirst.isEmpty() || !reach.contains(sourcesFirst.get())) {
        sourcesFirstFailures++;
        if (example == null) {
          example = program.name() + ": state " + s + ", chosen " + sourcesFirst.orElse(null);
        }
      }
    }
    return new Outcome(
        true,
        reach.size(),
        needRule,
        withUnreachable,
        factorFailures,
        writeFirstFailures,
        sourcesFirstFailures,
        example);
  }

  /** One line per action of an execution: key, kind, source or value, later keys. */
  private static String describe(Exec e) {
    StringBuilder out = new StringBuilder();
    for (long m = e.actions & ~1L; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      int ev = e.eventOf[k];
      boolean read = (e.reads & (1L << k)) != 0;
      out.append("    key ").append(k).append(read ? " read from key " + e.source[ev]
              + " value " + e.valueRead[ev] : " write value " + e.value[ev])
          .append(", happens before keys ").append(Long.toBinaryString(e.hbOf(k)))
          .append('\n');
    }
    return out.toString();
  }

  /** Prints the first states of one program at which the rule "sources first" fails. */
  private static void show(long seed, int maxAccesses) {
    Program program = RandomPrograms.generate(seed, maxAccesses);
    for (int t = 0; t < program.threads().size(); t++) {
      System.out.println("thread " + t + ": " + program.threads().get(t));
    }
    List<Exec> all = Executions.enumerate(program, 4);
    StageSearch search = new StageSearch(all, 1_000_000);
    search.run();
    Set<StageSearch.State> reach = search.reachable();
    int shown = 0;
    for (StageSearch.State s : reach) {
      if (s.commit() == 1L || s.before() != s.commit() || shown == 3) {
        continue;
      }
      List<String> lines = new ArrayList<>();
      boolean otherExec = false;
      boolean sameExecUnreachable = false;
      for (int j = 0; j < all.size(); j++) {
        long rest = s.commit() & ~1L;
        for (long sub = (rest - 1) & rest; ; sub = (sub - 1) & rest) {
          StageSearch.State t = new StageSearch.State(j, sub | 1L, s.commit(), List.of());
          if (search.isStage(t) && sourcesClosed(all.get(j), t) && search.isStep(t, s)) {
            otherExec |= j != s.exec();
            sameExecUnreachable |= j == s.exec() && !reach.contains(t);
            lines.add("  predecessor exec " + j + " batch "
                + Long.toBinaryString(s.commit() & ~t.before())
                + (reach.contains(t) ? " reachable" : " UNREACHABLE"));
          }
          if (sub == 0) {
            break;
          }
        }
      }
      if (!otherExec && sameExecUnreachable) {
        shown++;
        System.out.println("state exec " + s.exec() + " commit "
            + Long.toBinaryString(s.commit()));
        System.out.print(describe(all.get(s.exec())));
        lines.forEach(System.out::println);
      }
    }
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states]}. */
  public static void main(String[] args) {
    if (args[0].equals("show")) {
      show(Long.parseLong(args[1]), args.length > 2 ? Integer.parseInt(args[2]) : 6);
      return;
    }
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    int applicable = 0;
    int programsWithUnreachable = 0;
    int programsWriteFirst = 0;
    int programsSourcesFirst = 0;
    long reachable = 0;
    long needRule = 0;
    long withUnreachable = 0;
    long factor = 0;
    long writeFirst = 0;
    long sourcesFirst = 0;
    List<String> examples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      Outcome o = check(RandomPrograms.generate(seed, maxAccesses), 4, maxStates);
      if (!o.applicable()) {
        continue;
      }
      applicable++;
      reachable += o.reachable();
      needRule += o.needRule();
      withUnreachable += o.withUnreachablePredecessor();
      factor += o.factorFailures();
      writeFirst += o.writeFirstFailures();
      sourcesFirst += o.sourcesFirstFailures();
      programsWithUnreachable += o.withUnreachablePredecessor() > 0 ? 1 : 0;
      programsWriteFirst += o.writeFirstFailures() > 0 ? 1 : 0;
      programsSourcesFirst += o.sourcesFirstFailures() > 0 ? 1 : 0;
      if (o.example() != null && examples.size() < 5) {
        examples.add("seed " + seed + " " + o.example());
      }
    }
    System.out.println("programs without synchronization, search complete: " + applicable);
    System.out.println("reachable states: " + reachable);
    System.out.println("states (E, C, C), not initial: " + needRule);
    System.out.println(
        "  with an unreachable predecessor: " + withUnreachable
            + " (programs: " + programsWithUnreachable + ")");
    System.out.println("failures of (E, C', C') for states (E, C', C): " + factor);
    System.out.println(
        "rule 'write first' chooses an unreachable state: " + writeFirst
            + " (programs: " + programsWriteFirst + ")");
    System.out.println(
        "rule 'sources first' chooses an unreachable state: " + sourcesFirst
            + " (programs: " + programsSourcesFirst + ")");
    examples.forEach(System.out::println);
  }
}
