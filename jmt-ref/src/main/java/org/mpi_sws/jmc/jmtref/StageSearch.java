package org.mpi_sws.jmc.jmtref;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The forward form of justification: a transition system over stage states whose reachable
 * accepting states are claimed to carry exactly the valid executions.
 *
 * <p>A <em>stage state</em> is a tuple {@code (E, C', C, S)} of an execution {@code E} of the
 * program, two sets of keys with {@code {init} ⊆ C' ⊆ C ⊆ actions(E)} (the keys committed before
 * the current stage and the keys committed now), and a set {@code S} of frozen key pairs, such
 * that
 *
 * <ul>
 *   <li>(I1) every read of {@code E} outside {@code C'} reads a happens-before-earlier write;
 *   <li>(I2) every read in {@code C \ C'} reads from a write in {@code C'};
 *   <li>(I3) every pair of {@code S} is a synchronizes-with edge of {@code E}.
 * </ul>
 *
 * <p>The state is <em>initial</em> if {@code C' = C = {init}} and {@code S} is empty, and
 * <em>accepting</em> if {@code C = actions(E)}. A <em>step</em> leads from {@code (E, C', C, S)}
 * to a stage state {@code (E+, C, C+, S+)} if
 *
 * <ul>
 *   <li>(F2), (F3) happens-before and the synchronization order of {@code E+} and {@code E} agree
 *       on {@code C};
 *   <li>(F4) the writes in {@code C} write the same values in {@code E+} and {@code E};
 *   <li>(F5) the reads in {@code C'} have the same sources in {@code E+} and {@code E};
 *   <li>(F7) every read in {@code C \ C'} reads in {@code E+} from a write in {@code C'};
 *   <li>(F8) {@code S+} is {@code S} together with the edges that {@code C+} freezes in
 *       {@code E+}.
 * </ul>
 *
 * <p>This class computes the reachable stage states by exhaustive search, checking every
 * condition as stated. It does not use the search for justifications of {@link Justifier}, so the
 * two can be compared.
 */
public final class StageSearch {

  /** A stage state; {@code exec} is an index into the list of executions. */
  public record State(int exec, long before, long commit, List<Integer> frozen) {}

  private final List<Exec> all;
  private final int maxStates;
  private final Map<State, Set<State>> successors = new HashMap<>();

  /**
   * A condition to leave out ("I1", "I2", "I3", "F2", "F3", "F4", "F5", "F7", "F8"), or null. With
   * a condition left out the search computes a different transition system; this is used only to
   * confirm that the comparison with {@link Justifier} detects a wrong definition.
   */
  private final String omitted;

  /**
   * Creates a search.
   *
   * @param all all consistent executions of the program, pairwise different
   * @param maxStates the number of reachable states after which {@link #run} gives up
   */
  public StageSearch(List<Exec> all, int maxStates) {
    this(all, maxStates, null);
  }

  StageSearch(List<Exec> all, int maxStates, String omitted) {
    this.all = all;
    this.maxStates = maxStates;
    this.omitted = omitted;
  }

  private boolean on(String condition) {
    return !condition.equals(omitted);
  }

  /**
   * Computes the reachable stage states and the steps between them.
   *
   * @return false if there are more than {@code maxStates} reachable states
   */
  public boolean run() {
    Deque<State> todo = new ArrayDeque<>();
    for (int i = 0; i < all.size(); i++) {
      State s = new State(i, 1L, 1L, List.of());
      if (isStageState(s)) {
        successors.put(s, new HashSet<>());
        todo.add(s);
      }
    }
    while (!todo.isEmpty()) {
      State s = todo.poll();
      Set<State> out = successors.get(s);
      for (int i = 0; i < all.size(); i++) {
        Exec next = all.get(i);
        if (!stepConditions(s, next)) {
          continue;
        }
        long free = next.actions & ~s.commit;
        // Enumerate every commit set C+ with C ⊆ C+ ⊆ actions(E+).
        for (long add = free; ; add = (add - 1) & free) {
          long commit = s.commit | add;
          TreeSet<Integer> frozen = new TreeSet<>(s.frozen);
          if (on("F8")) {
            for (int edge : next.frozen(commit)) {
              frozen.add(edge);
            }
          }
          State t = new State(i, s.commit, commit, List.copyOf(frozen));
          if (isStageState(t)) {
            out.add(t);
            if (!successors.containsKey(t)) {
              if (successors.size() >= maxStates) {
                return false;
              }
              successors.put(t, new HashSet<>());
              todo.add(t);
            }
          }
          if (add == 0) {
            break;
          }
        }
      }
    }
    return true;
  }

  /** Whether {@code s} is a stage state, reachable or not. */
  boolean isStage(State s) {
    return isStageState(s);
  }

  /** Whether there is a step from the stage state {@code s} to the stage state {@code t}. */
  boolean isStep(State s, State t) {
    Exec next = all.get(t.exec);
    if (t.before != s.commit || !stepConditions(s, next) || !isStageState(t)) {
      return false;
    }
    TreeSet<Integer> frozen = new TreeSet<>(s.frozen);
    for (int edge : next.frozen(t.commit)) {
      frozen.add(edge);
    }
    return t.frozen.equals(List.copyOf(frozen));
  }

  /** The well-formedness conditions of a stage state, including (I1) to (I3). */
  private boolean isStageState(State s) {
    Exec e = all.get(s.exec);
    if ((s.before & 1L) == 0 || (s.before & ~s.commit) != 0 || (s.commit & ~e.actions) != 0) {
      return false;
    }
    if (on("I1") && (e.unjustified & ~s.before) != 0) {
      return false;
    }
    for (long m = s.commit & ~s.before & e.reads; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      if (on("I2") && (s.before & (1L << e.source[e.eventOf[r]])) == 0) {
        return false;
      }
    }
    for (int edge : s.frozen) {
      if (on("I3") && !e.isSw(edge / 64, edge % 64)) {
        return false;
      }
    }
    return true;
  }

  /** Conditions (F2) to (F7) for a step from {@code s} to a state with execution {@code next}. */
  private boolean stepConditions(State s, Exec next) {
    Exec e = all.get(s.exec);
    long c = s.commit;
    if ((c & ~next.actions) != 0) {
      return false;
    }
    for (long m = c; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      if (on("F2") && (next.hbOf(k) & c) != (e.hbOf(k) & c)
          || on("F3") && (next.soOf(k) & c) != (e.soOf(k) & c)) {
        return false;
      }
      long bit = 1L << k;
      if (on("F4") && k != 0 && (e.writes & bit) != 0
          && next.value[next.eventOf[k]] != e.value[e.eventOf[k]]) {
        return false;
      }
      if ((e.reads & bit) != 0) {
        int source = next.source[next.eventOf[k]];
        if ((s.before & bit) != 0) {
          if (on("F5") && source != e.source[e.eventOf[k]]) {
            return false;
          }
        } else if (on("F7") && (s.before & (1L << source)) == 0) {
          return false;
        }
      }
    }
    return true;
  }

  /** The reachable stage states. Valid after {@link #run} returned true. */
  public Set<State> reachable() {
    return successors.keySet();
  }

  /** The successors of a reachable state. */
  public Set<State> successors(State s) {
    return successors.get(s);
  }

  /** Whether a state is accepting: all actions of its execution are committed. */
  public boolean isAccepting(State s) {
    return s.commit == all.get(s.exec).actions;
  }

  /**
   * The data of a state: the two commit sets, the frozen edges, and happens-before, the
   * synchronization order, the written values and the sources restricted to the commit set.
   * In the <em>step data</em> ({@code step} true) the sources are restricted to the keys
   * committed before the current stage.
   */
  public List<Object> data(State s, boolean step) {
    Exec e = all.get(s.exec);
    List<Object> out = new ArrayList<>();
    out.add(s.before);
    out.add(s.commit);
    out.add(s.frozen);
    long sourcesOn = step ? s.before : s.commit;
    for (long m = s.commit; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      long bit = 1L << k;
      long[] row = {
        e.hbOf(k) & s.commit,
        e.soOf(k) & s.commit,
        k != 0 && (e.writes & bit) != 0 ? e.value[e.eventOf[k]] : -1,
        (e.reads & sourcesOn & bit) != 0 ? e.source[e.eventOf[k]] : -1
      };
      out.add(Arrays.stream(row).boxed().toList());
    }
    return out;
  }
}
