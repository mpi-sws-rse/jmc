package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * An experiment on <em>parent functions</em> for the stage states of {@link StageSearch}.
 *
 * <p>A parent function maps every reachable non-initial stage state to a stage state that has a
 * step to it, using the state alone. An exploration that visits every reachable state once can be
 * built from a parent function whose values are reachable. This class evaluates candidate rules on
 * all reachable states of a program and counts the states at which a rule chooses an unreachable
 * state.
 *
 * <p>For a state {@code (E, C', C, Z)} with {@code C'} smaller than {@code C} the candidate parent
 * is {@code (E, C', C', Z')}. For a state {@code (E, C, C, Z)} a candidate parent is a state
 * {@code (E-, C'', C, Z-)} with a step to it whose <em>batch</em> {@code C \ C''} is not empty.
 * Candidates are restricted by a property of all reachable states that is not a condition of a
 * stage state: every read of the first commit set reads from a write of that set.
 *
 * <p>The set of frozen edges of the parent is chosen in one of two ways. With {@code F} the
 * edges that the commit set of the given state freezes in its execution: <em>least</em> is
 * {@code Z \ F} together with the edges the parent's own commit set freezes; <em>same</em> is
 * {@code Z}.
 *
 * <p>Among the candidates of a state {@code (E, C, C, Z)}:
 *
 * <ul>
 *   <li>Rule "write first": if a write that no committed read reads from can be the batch with
 *       {@code E- = E}, take the one with the largest key; otherwise take a candidate with a
 *       smallest batch.
 *   <li>Rule "sources first": if there is a candidate in which a read of the batch has another
 *       source than in {@code E}, take one with a smallest batch; otherwise take a candidate with
 *       {@code E- = E} and a smallest batch none of whose keys happens before a committed read
 *       with a source that is not happens-before-earlier, the largest key first; otherwise a
 *       candidate with {@code E- = E} and a smallest batch; otherwise any candidate with a
 *       smallest batch.
 * </ul>
 */
public final class ParentCheck {

  /** The outcome for one program; the arrays are indexed by the choice of frozen edges. */
  public record Outcome(
      boolean complete,
      boolean synchronization,
      int reachable,
      int needRule,
      int needFactor,
      int[] factorFailures,
      int[] writeFirstFailures,
      int[] sourcesFirstFailures,
      int[] sourcesFirstFailuresAnyFrozen) {}

  /** States whose chosen parent has reachable versions but none with least frozen edges. */
  private static final java.util.concurrent.atomic.AtomicLong noLeastFrozen =
      new java.util.concurrent.atomic.AtomicLong();

  /**
   * States {@code (E, C', C)} with no reachable state {@code (E, C', C')}, with any frozen edges,
   * that has a step to them.
   */
  static final java.util.concurrent.atomic.AtomicLong noFactor =
      new java.util.concurrent.atomic.AtomicLong();

  /** Candidate parents, by kind of program (0: no synchronization actions). */
  static final java.util.concurrent.atomic.AtomicLong[] candidateCount = counters();

  /** Candidate parents that are not reachable. */
  static final java.util.concurrent.atomic.AtomicLong[] unreachableCandidates = counters();

  /** States with a candidate parent that is not reachable. */
  static final java.util.concurrent.atomic.AtomicLong[] statesWithUnreachableCandidate =
      counters();

  private static java.util.concurrent.atomic.AtomicLong[] counters() {
    return new java.util.concurrent.atomic.AtomicLong[] {
      new java.util.concurrent.atomic.AtomicLong(), new java.util.concurrent.atomic.AtomicLong()
    };
  }

  /** Stage states, of programs without synchronization actions, that satisfy the conditions. */
  static final java.util.concurrent.atomic.AtomicLong conditionStates =
      new java.util.concurrent.atomic.AtomicLong();

  /** Those that are not reachable. */
  static final java.util.concurrent.atomic.AtomicLong conditionsNotReachable =
      new java.util.concurrent.atomic.AtomicLong();

  /** Reachable states that do not satisfy the conditions. */
  static final java.util.concurrent.atomic.AtomicLong reachableNotConditions =
      new java.util.concurrent.atomic.AtomicLong();

  /**
   * With the system property {@code jmtref.strict}, a witness must agree with the execution of
   * the state on the sources of all reads listed before, not only of those whose source in the
   * witness is not happens-before-earlier.
   */
  private static final boolean STRICT = Boolean.getBoolean("jmtref.strict");

  private static final int LEAST = 0;
  private static final int SAME = 1;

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

  /** Whether some read of {@code batch} has different sources in {@code a} and {@code b}. */
  private static boolean changesSource(Exec a, Exec b, long batch) {
    for (long m = batch & a.reads; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      if (a.source[a.eventOf[r]] != b.source[b.eventOf[r]]) {
        return true;
      }
    }
    return false;
  }

  /** Whether every read of the first commit set reads from a write of that set. */
  private static boolean sourcesClosed(Exec e, long before) {
    for (long m = before & e.reads; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      if ((before & (1L << e.source[e.eventOf[r]])) == 0) {
        return false;
      }
    }
    return true;
  }

  /** Whether the key {@code w} is {@code init} or a write of both executions with one value. */
  private static boolean sameWrite(Exec x, Exec e, int w) {
    return w == 0
        || ((x.writes & e.writes & (1L << w)) != 0
            && e.value[e.eventOf[w]] == x.value[x.eventOf[w]]);
  }

  /**
   * Whether the keys of the first commit set can be listed so that each key {@code k} has a
   * witness: an execution that contains {@code k} and agrees with {@code e} on the keys listed
   * before {@code k}, in the following sense. Every read of the witness whose source is not
   * happens-before-earlier is listed before {@code k} and has its source of {@code e}; every
   * write listed before {@code k} has its value of {@code e}; the happens-before order on the
   * keys listed up to {@code k} is that of {@code e}. If {@code k} is a write, it has its value
   * of {@code e} in the witness. If {@code k} is a read, its sources in the witness and in
   * {@code e} are listed before it, and the first is happens-before-earlier.
   *
   * <p>The witness of {@code k} is the execution of the state that commits {@code k}.
   */
  private static boolean hasHistory(List<Exec> all, Exec e, long before) {
    return hasHistory(all, e, before & ~1L, 1L, new java.util.HashSet<>());
  }

  /**
   * Whether the keys {@code todo} can be listed after the keys {@code done}. A key that has a
   * witness after one list may have none after a longer one, so all orders are tried; {@code
   * dead} holds the sets {@code done} from which the listing cannot be completed.
   */
  private static boolean hasHistory(
      List<Exec> all, Exec e, long todo, long done, Set<Long> dead) {
    if (todo == 0) {
      return true;
    }
    if (dead.contains(done)) {
      return false;
    }
    for (long m = todo; m != 0; m &= m - 1) {
      long bit = Long.lowestOneBit(m);
      if (hasWitness(all, e, Long.numberOfTrailingZeros(m), done)
          && hasHistory(all, e, todo & ~bit, done | bit, dead)) {
        return true;
      }
    }
    dead.add(done);
    return false;
  }

  /** Whether the key {@code k} has a witness after the listed keys {@code done}. */
  private static boolean hasWitness(List<Exec> all, Exec e, int k, long done) {
    long bit = 1L << k;
    boolean read = (e.reads & bit) != 0;
    if (read && (done & (1L << e.source[e.eventOf[k]])) == 0) {
      return false;
    }
    for (Exec x : all) {
      if ((x.actions & bit) == 0 || (x.unjustified & ~done) != 0 || (done & ~x.actions) != 0) {
        continue;
      }
      if (((x.reads & bit) != 0) != read || ((x.writes ^ e.writes) & bit) != 0) {
        continue;
      }
      if ((e.writes & bit) != 0 && !sameWrite(x, e, k)) {
        continue;
      }
      if (read
          && ((x.unjustified & bit) != 0 || (done & (1L << x.source[x.eventOf[k]])) == 0)) {
        continue;
      }
      boolean agree = true;
      for (long u = STRICT ? (done & x.reads) | x.unjustified : x.unjustified;
          u != 0 && agree;
          u &= u - 1) {
        int q = Long.numberOfTrailingZeros(u);
        agree = (e.reads & (1L << q)) != 0 && e.source[e.eventOf[q]] == x.source[x.eventOf[q]];
      }
      long upTo = done | bit;
      for (long u = upTo & ~1L; u != 0 && agree; u &= u - 1) {
        int q = Long.numberOfTrailingZeros(u);
        agree = (x.hbOf(q) & upTo) == (e.hbOf(q) & upTo);
        if (agree && q != k && (e.writes & (1L << q)) != 0) {
          agree = sameWrite(x, e, q);
        }
      }
      if (agree) {
        return true;
      }
    }
    return false;
  }

  /** The sorted sets of edges that contain {@code low} and lie inside {@code high}. */
  private static List<List<Integer>> between(List<Integer> low, List<Integer> high) {
    List<Integer> free = new ArrayList<>(high);
    free.removeAll(low);
    List<List<Integer>> out = new ArrayList<>();
    for (int mask = 0; mask < (1 << free.size()); mask++) {
      TreeSet<Integer> set = new TreeSet<>(low);
      for (int i = 0; i < free.size(); i++) {
        if ((mask & (1 << i)) != 0) {
          set.add(free.get(i));
        }
      }
      out.add(List.copyOf(set));
    }
    return out;
  }

  /**
   * The frozen edges of a candidate parent with execution {@code parent} and commit set {@code
   * commit} of the state {@code s} with execution {@code e}.
   */
  private static List<Integer> frozenOf(
      int choice, StageSearch.State s, Exec e, Exec parent, long commit) {
    if (choice == SAME) {
      return s.frozen();
    }
    TreeSet<Integer> out = new TreeSet<>(s.frozen());
    for (int edge : e.frozen(s.commit())) {
      out.remove(edge);
    }
    for (int edge : parent.frozen(commit)) {
      out.add(edge);
    }
    return List.copyOf(out);
  }

  private static boolean containsAll(List<Integer> set, int[] edges) {
    for (int edge : edges) {
      if (!set.contains(edge)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether every given frozen edge that {@code e} does not freeze for {@code commit} has a
   * cause in {@code before}: a key that is the target of the edge or happens after it. Such an
   * edge was frozen at an earlier state, whose second commit set lies inside {@code before}.
   */
  private static boolean olderEdgesHaveCause(
      Exec e, List<Integer> frozen, long before, long commit) {
    int[] own = e.frozen(commit);
    for (int edge : frozen) {
      boolean older = true;
      for (int o : own) {
        if (o == edge) {
          older = false;
          break;
        }
      }
      int y = edge % 64;
      if (older && (before & ((1L << y) | e.hbOf(y))) == 0) {
        return false;
      }
    }
    return true;
  }

  /** Orders candidate parents of {@code s} by the size of the batch, then the batch, then the execution. */
  private static Comparator<StageSearch.State> smallestBatch(StageSearch.State s) {
    return Comparator.<StageSearch.State>comparingInt(t -> Long.bitCount(s.commit() & ~t.before()))
        .thenComparing(t -> -(s.commit() & ~t.before()))
        .thenComparingInt(StageSearch.State::exec);
  }

  /** The frozen edges of the state that its own execution does not freeze. */
  private static List<Integer> foreign(Exec e, StageSearch.State s) {
    List<Integer> out = new ArrayList<>(s.frozen());
    for (int edge : e.frozen(s.commit())) {
      out.remove(Integer.valueOf(edge));
    }
    return out;
  }

  /**
   * The candidate parents of a state {@code (E, C, C)}: the stage states with the second commit
   * set {@code C}, a smaller first commit set, one of the given sets of frozen edges that
   * contains the edges their execution freezes for {@code C}, the two other necessary conditions
   * for reachability, and a step to the state.
   */
  private static List<StageSearch.State> candidates(
      StageSearch search, List<Exec> all, StageSearch.State s, List<List<Integer>> frozens) {
    List<StageSearch.State> preds = new ArrayList<>();
    long rest = s.commit() & ~1L;
    for (int j = 0; j < all.size(); j++) {
      Exec parent = all.get(j);
      for (List<Integer> frozen : frozens) {
        for (long sub = (rest - 1) & rest; ; sub = (sub - 1) & rest) {
          StageSearch.State t = new StageSearch.State(j, sub | 1L, s.commit(), frozen);
          if (search.isStage(t)
              && containsAll(frozen, parent.frozen(s.commit()))
              && olderEdgesHaveCause(parent, frozen, t.before(), s.commit())
              && sourcesClosed(parent, t.before())
              && hasHistory(all, parent, t.before())
              && search.isStep(t, s)) {
            preds.add(t);
          }
          if (sub == 0) {
            break;
          }
        }
      }
    }
    return preds;
  }

  /**
   * The rule "sources first". In this order: a parent in which a read of the batch has another
   * source; a parent in another execution that freezes an edge the execution of the state does
   * not freeze; a parent in the same execution whose batch has no end of such an edge and does
   * not happen before a committed read whose source is not happens-before-earlier; a parent in
   * the same execution; any parent.
   * Within a class, the smallest batch, then the fewest frozen edges. A parent in the same
   * execution has the frozen edges of the state.
   */
  private static Optional<StageSearch.State> choose(
      List<Exec> all, StageSearch.State s, List<StageSearch.State> preds) {
    Exec e = all.get(s.exec());
    Comparator<StageSearch.State> smallestBatch = smallestBatch(s);
    List<Integer> foreign = foreign(e, s);
    // The keys at the ends of those edges. They were committed in an earlier execution.
    long ends = 0;
    for (int edge : foreign) {
      ends |= (1L << (edge >> 6)) | (1L << (edge & 63));
    }
    final long foreignEnds = ends;
    Optional<StageSearch.State> second =
        preds.stream()
            .filter(t -> changesSource(all.get(t.exec()), e, s.commit() & ~t.before()))
            .min(smallestBatch.thenComparingInt(t -> t.frozen().size()));
    if (second.isEmpty()) {
      second =
          preds.stream()
              .filter(t -> t.exec() != s.exec())
              .filter(
                  t -> {
                    for (int edge : all.get(t.exec()).frozen(s.commit())) {
                      if (foreign.contains(edge)) {
                        return true;
                      }
                    }
                    return false;
                  })
              .min(smallestBatch.thenComparingInt(t -> t.frozen().size()));
    }
    if (second.isEmpty()) {
      second =
          preds.stream()
              .filter(t -> t.exec() == s.exec() && t.frozen().equals(s.frozen()))
              .filter(
                  t -> {
                    long batch = s.commit() & ~t.before();
                    if ((batch & foreignEnds) != 0) {
                      return false;
                    }
                    for (long m = batch; m != 0; m &= m - 1) {
                      if ((e.hbOf(Long.numberOfTrailingZeros(m)) & e.unjustified & s.commit())
                          != 0) {
                        return false;
                      }
                    }
                    return true;
                  })
              .min(smallestBatch);
    }
    if (second.isEmpty()) {
      second = preds.stream().filter(t -> t.exec() == s.exec() && t.frozen().equals(s.frozen())).min(smallestBatch);
    }
    if (second.isEmpty()) {
      second = preds.stream().min(smallestBatch.thenComparingInt(t -> t.frozen().size()));
    }
    return second;
  }

  /** Runs the experiment on one program. */
  public static Outcome check(Program program, int omega, int maxStates) {
    List<Exec> all = Executions.enumerate(program, omega);
    StageSearch search = new StageSearch(all, maxStates);
    boolean sync = hasSynchronization(all);
    int[] factor = new int[2];
    int[] writeFirst = new int[2];
    int[] sourcesFirst = new int[2];
    int[] anyFrozen = new int[2];
    if (!search.run()) {
      return new Outcome(false, sync, 0, 0, 0, factor, writeFirst, sourcesFirst, anyFrozen);
    }
    Set<StageSearch.State> reach = search.reachable();
    // The reachable states without their frozen edges.
    java.util.Map<List<Long>, List<StageSearch.State>> shapes = new java.util.HashMap<>();
    for (StageSearch.State s : reach) {
      shapes
          .computeIfAbsent(List.of((long) s.exec(), s.before(), s.commit()), k -> new ArrayList<>())
          .add(s);
    }
    if (!sync) {
      // Without synchronization actions no edge is frozen. Compare the reachable states with
      // the stage states in which every read of the first commit set reads a write of that set
      // and has a history.
      for (int j = 0; j < all.size(); j++) {
        Exec x = all.get(j);
        long keys = x.actions & ~1L;
        for (long commit = keys; ; commit = (commit - 1) & keys) {
          for (long before = commit; ; before = (before - 1) & commit) {
            StageSearch.State t = new StageSearch.State(j, before | 1L, commit | 1L, List.of());
            if (search.isStage(t)) {
              boolean k = sourcesClosed(x, t.before()) && hasHistory(all, x, t.before());
              boolean r = reach.contains(t);
              if (k && !r) {
                conditionsNotReachable.incrementAndGet();
              }
              if (r && !k) {
                reachableNotConditions.incrementAndGet();
              }
              if (k) {
                conditionStates.incrementAndGet();
              }
            }
            if (before == 0) {
              break;
            }
          }
          if (commit == 0) {
            break;
          }
        }
      }
    }
    int needRule = 0;
    int needFactor = 0;
    for (StageSearch.State s : reach) {
      if (s.commit() == 1L) {
        continue;
      }
      Exec e = all.get(s.exec());
      if (s.before() != s.commit()) {
        needFactor++;
        boolean some = false;
        for (StageSearch.State t :
            shapes.getOrDefault(List.of((long) s.exec(), s.before(), s.before()), List.of())) {
          if (search.isStep(t, s)) {
            some = true;
            break;
          }
        }
        if (!some) {
          noFactor.incrementAndGet();
        }
        for (int choice = 0; choice < 2; choice++) {
          StageSearch.State t =
              new StageSearch.State(
                  s.exec(), s.before(), s.before(), frozenOf(choice, s, e, e, s.before()));
          if (!reach.contains(t) || !search.isStep(t, s)) {
            factor[choice]++;
          }
        }
        continue;
      }
      needRule++;
      Comparator<StageSearch.State> smallestBatch = smallestBatch(s);
      List<Integer> foreign = foreign(e, s);
      for (int choice = 0; choice < 2; choice++) {
        // With the choice "same" the parent has the frozen edges of the state. Otherwise it
        // has any set between the edges that the execution of the state does not freeze and
        // all edges of the state.
        List<StageSearch.State> preds =
            candidates(
                search, all, s,
                choice == SAME ? List.of(s.frozen()) : between(foreign, s.frozen()));
        Optional<StageSearch.State> first =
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
        if (first.isEmpty()) {
          first = preds.stream().min(smallestBatch);
        }
        if (choice == LEAST) {
          int g = sync ? 1 : 0;
          candidateCount[g].addAndGet(preds.size());
          boolean bad = false;
          for (StageSearch.State t : preds) {
            if (!reach.contains(t)) {
              unreachableCandidates[g].incrementAndGet();
              bad = true;
            }
          }
          if (bad) {
            statesWithUnreachableCandidate[g].incrementAndGet();
          }
        }
        Optional<StageSearch.State> second = choose(all, s, preds);
        if (first.isEmpty() || !reach.contains(first.get())) {
          writeFirst[choice]++;
        }
        if (second.isEmpty() || !reach.contains(second.get())) {
          sourcesFirst[choice]++;
        }
        // The reachable states with the execution and commit sets of the chosen state, and
        // any frozen edges, that have a step to the given state.
        List<StageSearch.State> withStep = new ArrayList<>();
        if (second.isPresent()) {
          StageSearch.State c = second.get();
          for (StageSearch.State t :
              shapes.getOrDefault(List.of((long) c.exec(), c.before(), c.commit()), List.of())) {
            if (search.isStep(t, s)) {
              withStep.add(t);
            }
          }
        }
        if (withStep.isEmpty()) {
          anyFrozen[choice]++;
        } else if (choice == LEAST
            && withStep.stream()
                .noneMatch(
                    t -> withStep.stream().allMatch(u -> u.frozen().containsAll(t.frozen())))) {
          noLeastFrozen.incrementAndGet();
        }
      }
    }
    return new Outcome(
        true, sync, reach.size(), needRule, needFactor, factor, writeFirst, sourcesFirst, anyFrozen);
  }

  /** One line per action of an execution: key, kind, source or value, later keys. */
  private static String describe(Exec e) {
    StringBuilder out = new StringBuilder();
    for (long m = e.actions & ~1L; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      int ev = e.eventOf[k];
      boolean read = (e.reads & (1L << k)) != 0;
      out.append("    key ").append(k)
          .append(read ? " read from key " + e.source[ev] + " value " + e.valueRead[ev] : "")
          .append((e.writes & (1L << k)) != 0 ? " write value " + e.value[ev] : "")
          .append(", happens before keys ").append(Long.toBinaryString(e.hbOf(k)))
          .append('\n');
    }
    return out.toString();
  }

  /**
   * Prints the states {@code (E, C, C)} of one program that have a candidate parent but no
   * reachable state among the candidates preferred by the rule "sources first", with all
   * candidates. Frozen edges are ignored.
   */
  private static void show(long seed, int maxAccesses, boolean mostlyVolatile) {
    Program program = RandomPrograms.generate(seed, maxAccesses, mostlyVolatile);
    for (int t = 0; t < program.threads().size(); t++) {
      System.out.println("thread " + t + ": " + program.threads().get(t));
    }
    List<Exec> all = Executions.enumerate(program, 4);
    StageSearch search = new StageSearch(all, 1_000_000);
    search.run();
    Set<List<Long>> shapes = new java.util.HashSet<>();
    for (StageSearch.State s : search.reachable()) {
      shapes.add(List.of((long) s.exec(), s.before(), s.commit()));
    }
    Set<List<Long>> seen = new java.util.HashSet<>();
    for (StageSearch.State s : search.reachable()) {
      if (s.commit() == 1L || s.before() != s.commit()
          || !seen.add(List.of((long) s.exec(), s.commit(), (long) s.frozen().hashCode()))) {
        continue;
      }
      Exec e = all.get(s.exec());
      List<String> lines = new ArrayList<>();
      List<StageSearch.State> preds = candidates(search, all, s, between(foreign(e, s), s.frozen()));
      for (StageSearch.State t : preds) {
        boolean ok = shapes.contains(List.of((long) t.exec(), t.before(), t.commit()));
        lines.add("  candidate exec " + t.exec() + " batch "
            + Long.toBinaryString(s.commit() & ~t.before())
            + (changesSource(all.get(t.exec()), e, s.commit() & ~t.before())
                ? " changes a source" : "")
            + " frozen " + t.frozen()
            + (search.reachable().contains(t) ? " REACHABLE" : "")
            + (ok ? "" : " (no frozen edges make it reachable)"));
      }
      for (StageSearch.State t : preds) {
        if (!search.reachable().contains(t)) {
          System.out.println("unreachable candidate of state exec " + s.exec() + " commit "
              + Long.toBinaryString(s.commit()) + " frozen " + s.frozen() + ": exec " + t.exec()
              + " before " + Long.toBinaryString(t.before()) + " frozen " + t.frozen());
        }
      }
      Optional<StageSearch.State> pick = choose(all, s, preds);
      boolean pickHasStep = pick.isPresent() && search.reachable().contains(pick.get());
      if (false) {
        for (StageSearch.State t : search.reachable()) {
          if (t.exec() == pick.get().exec() && t.before() == pick.get().before()
              && t.commit() == pick.get().commit() && search.isStep(t, s)) {
            pickHasStep = true;
            break;
          }
        }
      }
      if (pick.isEmpty()) {
        System.out.println("state exec " + s.exec() + " commit "
            + Long.toBinaryString(s.commit()) + " frozen " + s.frozen() + ": no candidate");
        for (StageSearch.State t : search.reachable()) {
          if (search.isStep(t, s)) {
            Exec x = all.get(t.exec());
            System.out.println("  reachable with a step: exec " + t.exec() + " before "
                + Long.toBinaryString(t.before()) + " commit " + Long.toBinaryString(t.commit())
                + " frozen " + t.frozen()
                + (sourcesClosed(x, t.before()) ? "" : ", sources not closed")
                + (hasHistory(all, x, t.before()) ? "" : ", no history"));
          }
        }
      }
      if (pick.isPresent() && !pickHasStep) {
        System.out.println("state exec " + s.exec() + " commit "
            + Long.toBinaryString(s.commit()) + ": rule picks exec " + pick.get().exec()
            + " batch " + Long.toBinaryString(s.commit() & ~pick.get().before())
            + " frozen " + pick.get().frozen());
        lines.forEach(System.out::println);
        System.out.println("  frozen edges of the state: " + s.frozen());
        for (StageSearch.State t : search.reachable()) {
          if (t.exec() == pick.get().exec() && t.before() == pick.get().before()
              && t.commit() == pick.get().commit()) {
            System.out.println("  the pick is reachable with frozen " + t.frozen()
                + (search.isStep(t, s) ? ", has a step" : ", no step"));
          }
        }
        // The reachable states with the picked execution whose commit sets lie inside the
        // picked ones and are maximal for inclusion.
        int pj = pick.get().exec();
        long pb = pick.get().before();
        long pc = pick.get().commit();
        List<List<Long>> inside = new ArrayList<>();
        for (List<Long> shape : shapes) {
          if (shape.get(0) == pj && (shape.get(1) & ~pb) == 0 && (shape.get(2) & ~pc) == 0) {
            inside.add(shape);
          }
        }
        for (List<Long> shape : shapes) {
          if (shape.get(0) == pj && Long.bitCount(shape.get(2)) <= 4) {
            System.out.println("  reachable with the picked execution: before "
                + Long.toBinaryString(shape.get(1)) + " commit "
                + Long.toBinaryString(shape.get(2)));
          }
        }
        for (List<Long> shape : inside) {
          boolean maximal = true;
          for (List<Long> other : inside) {
            if (!other.equals(shape)
                && (shape.get(1) & ~other.get(1)) == 0
                && (shape.get(2) & ~other.get(2)) == 0) {
              maximal = false;
            }
          }
          if (maximal) {
            System.out.println("  reachable inside the pick: before "
                + Long.toBinaryString(shape.get(1)) + " commit "
                + Long.toBinaryString(shape.get(2)));
          }
        }
      }
    }
    // Reachable states whose first commit set does not satisfy the conditions.
    int missing = 0;
    for (StageSearch.State s : search.reachable()) {
      Exec x = all.get(s.exec());
      if (!hasSynchronization(all)
          && !(sourcesClosed(x, s.before()) && hasHistory(all, x, s.before()))
          && missing++ < 12) {
        System.out.println("reachable, conditions fail: exec " + s.exec() + " before "
            + Long.toBinaryString(s.before()) + " commit " + Long.toBinaryString(s.commit())
            + (sourcesClosed(x, s.before()) ? "" : ", sources not closed"));
      }
    }
    // Stage states without frozen edges that satisfy the conditions and are not reachable.
    int gaps = 0;
    for (int j = 0; j < all.size() && !hasSynchronization(all); j++) {
      Exec x = all.get(j);
      long keys = x.actions & ~1L;
      for (long commit = keys; ; commit = (commit - 1) & keys) {
        for (long before = commit; ; before = (before - 1) & commit) {
          StageSearch.State t = new StageSearch.State(j, before | 1L, commit | 1L, List.of());
          if (search.isStage(t) && sourcesClosed(x, t.before())
              && hasHistory(all, x, t.before()) && !search.reachable().contains(t)
              && gaps++ < 12) {
            System.out.println("conditions hold, unreachable: exec " + j + " before "
                + Long.toBinaryString(t.before()) + " commit "
                + Long.toBinaryString(t.commit()));
          }
          if (before == 0) {
            break;
          }
        }
        if (commit == 0) {
          break;
        }
      }
    }
    // The states (E, C', C) for which (E, C', C') with the least frozen edges is unreachable or
    // has no step to them, with the reachable states (E, C', C') that do have a step.
    int printed = 0;
    for (StageSearch.State s : search.reachable()) {
      if (s.before() == s.commit() || printed >= 5) {
        continue;
      }
      Exec e = all.get(s.exec());
      StageSearch.State least =
          new StageSearch.State(
              s.exec(), s.before(), s.before(), frozenOf(LEAST, s, e, e, s.before()));
      if (search.reachable().contains(least) && search.isStep(least, s)) {
        continue;
      }
      printed++;
      System.out.println("state exec " + s.exec() + " before "
          + Long.toBinaryString(s.before()) + " commit " + Long.toBinaryString(s.commit())
          + " frozen " + s.frozen() + ": least frozen " + least.frozen()
          + (search.reachable().contains(least) ? " reachable, no step" : " unreachable"));
      for (StageSearch.State t : search.reachable()) {
        if (t.exec() == s.exec() && t.before() == s.before() && t.commit() == s.before()) {
          System.out.println("  reachable with frozen " + t.frozen()
              + (search.isStep(t, s) ? ", has a step" : ", no step"));
        }
      }
    }
    for (int j = 0; j < all.size(); j++) {
      System.out.println("execution " + j);
      System.out.print(describe(all.get(j)));
    }
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states] ["volatile"]}. */
  public static void main(String[] args) {
    if (args[0].equals("show")) {
      show(
          Long.parseLong(args[1]),
          args.length > 2 ? Integer.parseInt(args[2]) : 6,
          args.length > 3 && args[3].equals("volatile"));
      return;
    }
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    boolean mostlyVolatile = args.length > 4 && args[4].equals("volatile");
    // Index 0: programs without synchronization actions; index 1: the others.
    int[] complete = new int[2];
    long[] reachable = new long[2];
    long[] needRule = new long[2];
    long[] needFactor = new long[2];
    long[][] factor = new long[2][2];
    long[][] writeFirst = new long[2][2];
    long[][] sourcesFirst = new long[2][2];
    long[][] anyFrozen = new long[2][2];
    int[][] programsSourcesFirst = new int[2][2];
    int[][] programsFactor = new int[2][2];
    List<String> examples = new ArrayList<>();
    List<String> plainExamples = new ArrayList<>();
    List<String> factorExamples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      long unreachableBefore = unreachableCandidates[0].get();
      long gapBefore = conditionsNotReachable.get() + reachableNotConditions.get();
      Outcome o = check(RandomPrograms.generate(seed, maxAccesses, mostlyVolatile), 4, maxStates);
      if (conditionsNotReachable.get() + reachableNotConditions.get() > gapBefore) {
        System.out.println("seed " + seed + ": conditions and reachability differ");
      }
      if (unreachableCandidates[0].get() > unreachableBefore) {
        System.out.println("seed " + seed + ": unreachable candidate, no synchronization actions");
      }
      if (!o.complete()) {
        continue;
      }
      int g = o.synchronization() ? 1 : 0;
      complete[g]++;
      reachable[g] += o.reachable();
      needRule[g] += o.needRule();
      needFactor[g] += o.needFactor();
      for (int c = 0; c < 2; c++) {
        factor[g][c] += o.factorFailures()[c];
        writeFirst[g][c] += o.writeFirstFailures()[c];
        sourcesFirst[g][c] += o.sourcesFirstFailures()[c];
        anyFrozen[g][c] += o.sourcesFirstFailuresAnyFrozen()[c];
        programsFactor[g][c] += o.factorFailures()[c] > 0 ? 1 : 0;
        programsSourcesFirst[g][c] += o.sourcesFirstFailures()[c] > 0 ? 1 : 0;
      }
      if (o.sourcesFirstFailuresAnyFrozen()[LEAST] > 0 && examples.size() < 10) {
        examples.add("seed " + seed);
      }
      if (!o.synchronization() && o.sourcesFirstFailuresAnyFrozen()[LEAST] > 0) {
        plainExamples.add("seed " + seed);
      }
      if (o.factorFailures()[LEAST] > 0) {
        factorExamples.add("seed " + seed);
      }
    }
    String[] group = {"without synchronization actions", "with synchronization actions"};
    String[] choice = {"any subset", "same"};
    for (int g = 0; g < 2; g++) {
      System.out.println("programs " + group[g] + ", search complete: " + complete[g]);
      System.out.println("  reachable states: " + reachable[g]);
      System.out.println("  states (E, C', C), C' smaller than C: " + needFactor[g]);
      System.out.println("  states (E, C, C), not initial: " + needRule[g]);
      for (int c = 0; c < 2; c++) {
        System.out.println("  frozen edges of the parent: " + choice[c]);
        System.out.println(
            "    (E, C', C') unreachable or without a step: " + factor[g][c]
                + " (programs: " + programsFactor[g][c] + ")");
        System.out.println("    'write first' chooses an unreachable state: " + writeFirst[g][c]);
        System.out.println(
            "    'sources first' chooses an unreachable state: " + sourcesFirst[g][c]
                + " (programs: " + programsSourcesFirst[g][c] + ")");
        System.out.println(
            "    no reachable state with the chosen execution and commit sets has a step: "
                + anyFrozen[g][c]);
      }
    }
    System.out.println(
        "states whose chosen parent is reachable with several sets of frozen edges, none least: "
            + noLeastFrozen.get());
    System.out.println(
        "states (E, C', C) with no reachable (E, C', C') that has a step, any frozen edges: "
            + noFactor.get());
    for (int g = 0; g < 2; g++) {
      System.out.println(
          "candidate parents, programs " + group[g] + ": " + candidateCount[g].get()
              + ", unreachable: " + unreachableCandidates[g].get()
              + ", states with one: " + statesWithUnreachableCandidate[g].get());
    }
    System.out.println(
        "stage states with the conditions, no synchronization actions: " + conditionStates.get()
            + ", not reachable: " + conditionsNotReachable.get()
            + "; reachable without the conditions: " + reachableNotConditions.get());
    System.out.println("seeds with a failure of 'sources first', frozen edges ignored: " + examples);
    System.out.println(
        "seeds without synchronization actions with a failure of 'sources first': "
            + plainExamples);
    System.out.println(
        "seeds where (E, C', C') with the least frozen edges fails: " + factorExamples);
  }
}
