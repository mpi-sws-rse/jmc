package org.mpi_sws.jmc.jmtref;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides whether an execution is valid under the causality requirements of the Java Language
 * Specification (third edition, section 17.4.8), by exhaustive search for a justification.
 *
 * <p>A justification of a target execution {@code T} is a sequence of pairs of an execution
 * {@code E_i} of the same program and a commit set {@code C_i} of keys, with {@code C_0 = {init}},
 * {@code C_0 ⊆ C_1 ⊆ ... ⊆ C_n = actions(T)} and {@code E_n = T}, such that for every stage
 * {@code i}:
 *
 * <ol>
 *   <li>{@code C_i} is a subset of the actions of {@code E_i};
 *   <li>happens-before of {@code E_i} and of {@code T} agree on {@code C_i};
 *   <li>the synchronization orders of {@code E_i} and of {@code T} agree on {@code C_i};
 *   <li>the writes in {@code C_i} write the same values in {@code E_i} and in {@code T};
 *   <li>the reads in {@code C_(i-1)} read from the same writes in {@code E_i} and in {@code T};
 *   <li>every read of {@code E_i} outside {@code C_(i-1)} reads a happens-before-earlier write;
 *   <li>every read in {@code C_i} outside {@code C_(i-1)} reads, in {@code E_i} and in {@code T},
 *       from a write in {@code C_(i-1)};
 *   <li>every sufficient synchronization edge {@code (x, y)} of {@code E_i} such that {@code y}
 *       is in {@code C_i} or happens-before a key of {@code C_i} is a synchronizes-with edge of
 *       every later stage execution.
 * </ol>
 *
 * <p>Later stages depend on the earlier ones only through the last commit set and the set of
 * edges frozen so far by condition 8. The search explores these pairs and stops at the first
 * justification.
 */
public final class Justifier {

  /** One stage of a justification. */
  public record Stage(Exec exec, long commit) {}

  private record State(long commit, long frozen) {}

  /** Restrictions on the set of keys that one stage may commit. */
  public enum Batches {
    /** No restriction. */
    ANY,
    /** A stage commits one write that is not a read, or any set of reads (updates included). */
    SINGLE_WRITES,
    /** A stage commits at most one key. */
    SINGLE_ACTIONS
  }

  private final List<Exec> all;
  private final Batches batches;

  /**
   * Creates a justifier.
   *
   * @param all all consistent executions of the program
   */
  public Justifier(List<Exec> all) {
    this(all, Batches.ANY);
  }

  /**
   * Creates a justifier that searches only for justifications whose stages commit the given kind
   * of sets.
   *
   * @param all all consistent executions of the program
   */
  public Justifier(List<Exec> all, Batches batches) {
    this.all = all;
    this.batches = batches;
  }

  /** Whether {@code target} has a justification. */
  public boolean isValid(Exec target) {
    return justify(target) != null;
  }

  /** Returns a justification of {@code target}, or null if there is none. */
  public List<Stage> justify(Exec target) {
    Map<Integer, Integer> edgeIndex = new HashMap<>();
    for (int x = 0; x < target.size; x++) {
      long m = target.sw[x];
      while (m != 0) {
        int y = Long.numberOfTrailingZeros(m);
        m &= m - 1;
        edgeIndex.put(64 * target.keyOf[x] + y, edgeIndex.size());
      }
    }
    if (edgeIndex.size() > 63) {
      throw new IllegalArgumentException("more than 63 synchronizes-with edges");
    }
    int[] edgeOf = new int[edgeIndex.size()];
    edgeIndex.forEach((edge, i) -> edgeOf[i] = edge);
    List<Exec> candidates = new ArrayList<>();
    for (Exec e : all) {
      if ((e.unjustified & ~target.actions) == 0) {
        candidates.add(e);
      }
    }
    State start = new State(1L, 0L);
    Map<State, Stage> reachedBy = new HashMap<>();
    Map<State, State> parent = new HashMap<>();
    reachedBy.put(start, null);
    Deque<State> todo = new ArrayDeque<>();
    todo.push(start);
    while (!todo.isEmpty()) {
      State s = todo.pop();
      for (Exec e : candidates) {
        List<State> next = new ArrayList<>();
        boolean goal = successors(target, e, s, edgeIndex, edgeOf, next);
        if (goal) {
          List<Stage> stages = new ArrayList<>();
          stages.add(new Stage(target, target.actions));
          for (State at = s; reachedBy.get(at) != null; at = parent.get(at)) {
            stages.add(reachedBy.get(at));
          }
          Collections.reverse(stages);
          return stages;
        }
        for (State t : next) {
          if (!reachedBy.containsKey(t)) {
            reachedBy.put(t, new Stage(e, t.commit));
            parent.put(t, s);
            todo.push(t);
          }
        }
      }
    }
    return null;
  }

  /**
   * Computes the states reachable from {@code s} by one stage that uses the execution {@code e}.
   * Returns true if {@code e} is the target and all its actions can be committed.
   */
  private boolean successors(
      Exec target,
      Exec e,
      State s,
      Map<Integer, Integer> edgeIndex,
      int[] edgeOf,
      List<State> out) {
    long prev = s.commit;
    if ((e.unjustified & ~prev) != 0 || (prev & ~e.actions) != 0) {
      return false;
    }
    for (long m = s.frozen; m != 0; m &= m - 1) {
      int edge = edgeOf[Long.numberOfTrailingZeros(m)];
      if (!e.isSw(edge / 64, edge % 64)) {
        return false;
      }
    }
    for (long m = prev; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      if (!agrees(target, e, k, prev)) {
        return false;
      }
      if (k != 0 && (e.reads & (1L << k)) != 0
          && e.source[e.eventOf[k]] != target.source[target.eventOf[k]]) {
        return false;
      }
    }
    List<Integer> fresh = new ArrayList<>();
    for (long m = e.actions & target.actions & ~prev; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      if (!agrees(target, e, k, prev | (1L << k))) {
        continue;
      }
      boolean ok = true;
      for (long c = prev; c != 0 && ok; c &= c - 1) {
        int j = Long.numberOfTrailingZeros(c);
        ok = related(target, e, j, k);
      }
      if (ok && (e.reads & (1L << k)) != 0) {
        int inStage = e.source[e.eventOf[k]];
        int inTarget = target.source[target.eventOf[k]];
        ok = (prev & (1L << inStage)) != 0 && (prev & (1L << inTarget)) != 0;
      }
      if (ok) {
        fresh.add(k);
      }
    }
    return extend(target, e, s, fresh, 0, prev, edgeIndex, out);
  }

  /** Conditions 2 to 4 for key {@code k} against the keys of {@code set}. */
  private static boolean agrees(Exec target, Exec e, int k, long set) {
    if ((e.hbOf(k) & set) != (target.hbOf(k) & set)
        || (e.soOf(k) & set) != (target.soOf(k) & set)) {
      return false;
    }
    if (k != 0 && (e.writes & (1L << k)) != 0) {
      return e.value[e.eventOf[k]] == target.value[target.eventOf[k]];
    }
    return true;
  }

  /** Whether happens-before and synchronization order from {@code j} to {@code k} agree. */
  private static boolean related(Exec target, Exec e, int j, int k) {
    long bit = 1L << k;
    return (e.hbOf(j) & bit) == (target.hbOf(j) & bit)
        && (e.soOf(j) & bit) == (target.soOf(j) & bit);
  }

  /** Enumerates the commit sets that extend {@code commit} by pairwise compatible fresh keys. */
  private boolean extend(
      Exec target,
      Exec e,
      State s,
      List<Integer> fresh,
      int from,
      long commit,
      Map<Integer, Integer> edgeIndex,
      List<State> out) {
    if (from == fresh.size()) {
      long added = commit & ~s.commit;
      long writeOnly = added & e.writes & ~e.reads;
      if (batches == Batches.SINGLE_WRITES && writeOnly != 0 && Long.bitCount(added) != 1
          || batches == Batches.SINGLE_ACTIONS && Long.bitCount(added) > 1) {
        return false;
      }
      long frozen = s.frozen;
      for (int edge : e.frozen(commit)) {
        Integer i = edgeIndex.get(edge);
        if (i == null) {
          return false;
        }
        frozen |= 1L << i;
      }
      if (e == target && commit == target.actions) {
        return true;
      }
      out.add(new State(commit, frozen));
      return false;
    }
    if (extend(target, e, s, fresh, from + 1, commit, edgeIndex, out)) {
      return true;
    }
    int k = fresh.get(from);
    boolean ok = true;
    for (long m = commit & ~s.commit; m != 0 && ok; m &= m - 1) {
      int j = Long.numberOfTrailingZeros(m);
      ok = related(target, e, j, k) && related(target, e, k, j);
    }
    return ok && extend(target, e, s, fresh, from + 1, commit | (1L << k), edgeIndex, out);
  }
}
