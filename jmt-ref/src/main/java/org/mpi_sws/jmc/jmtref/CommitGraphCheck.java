package org.mpi_sws.jmc.jmtref;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Experiment on committed graphs, for programs without synchronization actions.
 *
 * <p>A <em>committed graph</em> is a set {@code D} of keys that contains the initialization
 * event, with a source in {@code D} for each of its reads and a value for each of its writes.
 * Its <em>witness</em> is an execution that contains {@code D} with these sources and values and
 * in which every read outside {@code D} reads a happens-before-earlier write. A committed graph
 * is represented by a witness and {@code D}; it is <em>consistent</em> if it has a witness.
 *
 * <p>A <em>step</em> adds one key {@code k} of the witness: the new graph keeps the sources,
 * values and happens-before order of the old one, a write {@code k} keeps its value of the old
 * witness, and a read {@code k} has its source of the old witness in {@code D} and receives any
 * source in {@code D}. A graph is <em>reachable</em> if steps lead to it from a graph with
 * {@code D = {init}}, and <em>complete</em> if {@code D} holds all actions of its witness.
 *
 * <p>The experiment compares the executions of the reachable complete graphs with the valid
 * executions, counts the witnesses of each graph, and tests whether a consistent graph with a
 * step to a reachable graph is reachable.
 */
public final class CommitGraphCheck {

  private CommitGraphCheck() {}

  /** A committed graph: the index of a witness and the committed keys. */
  record Node(int exec, long keys) {}

  /** Whether {@code keys} with the sources and values of {@code x} is a committed graph of x. */
  static boolean isNode(Exec x, long keys) {
    if ((keys & 1L) == 0 || (keys & ~x.actions) != 0 || (x.unjustified & ~keys) != 0) {
      return false;
    }
    for (long m = keys & x.reads; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      if ((keys & (1L << x.source[x.eventOf[r]])) == 0) {
        return false;
      }
    }
    return true;
  }

  /**
   * Whether {@code x} and {@code y} contain {@code keys} with the same happens-before order and
   * the same values of writes, and the same sources for the reads in {@code reads}.
   */
  static boolean agree(Exec x, Exec y, long keys, long reads) {
    if ((keys & ~x.actions) != 0 || (keys & ~y.actions) != 0) {
      return false;
    }
    for (long m = keys & ~1L; m != 0; m &= m - 1) {
      int q = Long.numberOfTrailingZeros(m);
      long bit = 1L << q;
      if ((x.hbOf(q) & keys) != (y.hbOf(q) & keys)
          || ((x.reads ^ y.reads) & bit) != 0
          || ((x.writes ^ y.writes) & bit) != 0) {
        return false;
      }
      if ((x.writes & bit) != 0 && x.value[x.eventOf[q]] != y.value[y.eventOf[q]]) {
        return false;
      }
      if ((reads & x.reads & bit) != 0 && x.source[x.eventOf[q]] != y.source[y.eventOf[q]]) {
        return false;
      }
    }
    return true;
  }

  /** Whether the committed graphs are equal: the witnesses agree on the committed keys. */
  static boolean same(List<Exec> all, Node a, Node b) {
    return a.keys() == b.keys() && agree(all.get(a.exec()), all.get(b.exec()), a.keys(), a.keys());
  }

  /** Whether adding the key {@code k} to {@code from} gives {@code to}. */
  static boolean isStep(List<Exec> all, Node from, Node to, int k) {
    long bit = 1L << k;
    Exec x = all.get(from.exec());
    Exec y = all.get(to.exec());
    if ((from.keys() & bit) != 0 || to.keys() != (from.keys() | bit) || (x.actions & bit) == 0) {
      return false;
    }
    if (!agree(x, y, to.keys(), from.keys())) {
      return false;
    }
    if ((x.reads & bit) != 0) {
      return (from.keys() & (1L << x.source[x.eventOf[k]])) != 0
          && (from.keys() & (1L << y.source[y.eventOf[k]])) != 0;
    }
    return true;
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states] [rule]}. */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    int complete = 0;
    long valid = 0;
    long validNoGraph = 0;
    long graphNotValid = 0;
    long stageStates = 0;
    long consistent = 0;
    long reachableGraphs = 0;
    long severalWitnesses = 0;
    long steps = 0;
    long needParent = 0;
    long unreachablePredecessors = 0;
    long graphsWithUnreachablePredecessor = 0;
    long largestKeyFails = 0;
    long parentFails = 0;
    long cores = 0;
    long corePredecessors = 0;
    long coreUnreachablePredecessors = 0;
    long ancestorGraphs = 0;
    long ownAncestors = 0;
    long ownDiffers = 0;
    List<String> ownExamples = new ArrayList<>();
    long ancestorCores = 0;
    long ancestorSuccessors = 0;
    long ancestorChildren = 0;
    long noMaximalPredecessor = 0;
    // Index: 0 maximal write, 1 maximal read, 2 other write, 3 other read; "maximal" means that
    // no committed key is happens-before-later than the removed key.
    long[] predecessorKinds = new long[4];
    long[] unreachableKinds = new long[4];
    boolean show = args.length > 4 && args[4].equals("show");
    long smallestKeyFails = 0;
    List<String> witnessExamples = new ArrayList<>();
    List<String> validExamples = new ArrayList<>();
    List<String> predecessorExamples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      Program program = RandomPrograms.generate(seed, maxAccesses, false);
      List<Exec> all = Executions.enumerate(program, 4);
      boolean sync = false;
      for (Exec e : all) {
        for (long[] rel : new long[][] {e.so, e.sw}) {
          for (long m : rel) {
            sync |= m != 0;
          }
        }
      }
      if (sync) {
        continue;
      }
      StageSearch search = new StageSearch(all, maxStates);
      if (!search.run()) {
        continue;
      }
      complete++;
      stageStates += search.reachable().size();
      if (show) {
        for (int t = 0; t < program.threads().size(); t++) {
          System.out.println("thread " + t + ": " + program.threads().get(t));
        }
        for (int j = 0; j < all.size(); j++) {
          System.out.println("execution " + j);
          System.out.print(ParentCheck.describe(all.get(j)));
        }
      }
      boolean[] isValid = new boolean[all.size()];
      for (StageSearch.State s : search.reachable()) {
        isValid[s.exec()] = true;
      }
      // The consistent committed graphs, one node per graph: the witness with the least index.
      List<Node> nodes = new ArrayList<>();
      for (int j = 0; j < all.size(); j++) {
        Exec x = all.get(j);
        long keys = x.actions & ~1L;
        for (long sub = keys; ; sub = (sub - 1) & keys) {
          Node n = new Node(j, sub | 1L);
          if (isNode(x, n.keys())) {
            boolean seen = false;
            for (int i = 0; i < j && !seen; i++) {
              seen = isNode(all.get(i), n.keys()) && same(all, new Node(i, n.keys()), n);
            }
            if (seen) {
              severalWitnesses++;
              if (witnessExamples.size() < 10) {
                witnessExamples.add("seed " + seed + " execution " + j + " keys "
                    + Long.toBinaryString(n.keys()));
              }
            } else {
              nodes.add(n);
            }
          }
          if (sub == 0) {
            break;
          }
        }
      }
      consistent += nodes.size();
      // Steps between the nodes and the reachable nodes.
      java.util.Map<Node, List<Node>> preds = new java.util.HashMap<>();
      java.util.Map<Node, List<Node>> succs = new java.util.HashMap<>();
      java.util.Map<Long, List<Node>> byKeys = new java.util.HashMap<>();
      for (Node n : nodes) {
        byKeys.computeIfAbsent(n.keys(), q -> new ArrayList<>()).add(n);
        preds.put(n, new ArrayList<>());
        succs.put(n, new ArrayList<>());
      }
      for (Node n : nodes) {
        Exec x = all.get(n.exec());
        for (long m = x.actions & ~n.keys(); m != 0; m &= m - 1) {
          int k = Long.numberOfTrailingZeros(m);
          for (Node t : byKeys.getOrDefault(n.keys() | (1L << k), List.of())) {
            if (isStep(all, n, t, k)) {
              succs.get(n).add(t);
              preds.get(t).add(n);
              steps++;
            }
          }
        }
      }
      Set<Node> reach = new HashSet<>();
      ArrayDeque<Node> todo = new ArrayDeque<>();
      for (Node n : byKeys.getOrDefault(1L, List.of())) {
        reach.add(n);
        todo.add(n);
      }
      while (!todo.isEmpty()) {
        for (Node t : succs.get(todo.poll())) {
          if (reach.add(t)) {
            todo.add(t);
          }
        }
      }
      reachableGraphs += reach.size();
      boolean[] hasGraph = new boolean[all.size()];
      for (Node n : reach) {
        if (n.keys() == all.get(n.exec()).actions) {
          hasGraph[n.exec()] = true;
        }
      }
      for (int j = 0; j < all.size(); j++) {
        if (isValid[j]) {
          valid++;
        }
        if (isValid[j] != hasGraph[j]) {
          if (isValid[j]) {
            validNoGraph++;
          } else {
            graphNotValid++;
          }
          if (validExamples.size() < 10) {
            validExamples.add("seed " + seed + " execution " + j);
          }
        }
      }
      // The parent of a reachable graph: the predecessor that removes the largest maximal key;
      // if no predecessor removes a maximal key (the graph is a core), the reachable
      // predecessor that removes the largest key.
      java.util.Map<Node, Node> parent = new java.util.HashMap<>();
      for (Node n : reach) {
        if (n.keys() == 1L) {
          continue;
        }
        Exec w = all.get(n.exec());
        Node best = null;
        boolean bestMaximal = false;
        for (Node p : preds.get(n)) {
          long k = n.keys() & ~p.keys();
          boolean maximal = (w.hbOf(Long.numberOfTrailingZeros(k)) & n.keys()) == 0;
          if (!maximal && !reach.contains(p)) {
            continue;
          }
          if (best == null
              || (maximal && !bestMaximal)
              || (maximal == bestMaximal
                  && Long.compareUnsigned(k, n.keys() & ~best.keys()) > 0)) {
            best = p;
            bestMaximal = maximal;
          }
        }
        if (best == null || !reach.contains(best)) {
          parentFails++;
        } else {
          parent.put(n, best);
        }
        if (!bestMaximal) {
          cores++;
          for (Node p : preds.get(n)) {
            corePredecessors++;
            if (!reach.contains(p)) {
              coreUnreachablePredecessors++;
            }
          }
        }
      }
      // The ancestors of the complete graphs.
      Set<Node> ancestors = new HashSet<>();
      for (Node n : reach) {
        if (n.keys() == all.get(n.exec()).actions) {
          for (Node c = n; c != null && ancestors.add(c); c = parent.get(c)) {
            if (c != n && c.keys() != 1L && !parent.containsKey(c)) {
              break;
            }
          }
        }
      }
      ancestorGraphs += ancestors.size();
      // A graph is an ancestor of its own completion (all keys of its witness committed) or not.
      for (Node n : reach) {
        Node c = new Node(n.exec(), all.get(n.exec()).actions);
        while (c != null && Long.bitCount(c.keys()) > Long.bitCount(n.keys())) {
          c = parent.get(c);
        }
        boolean own = n.equals(c);
        if (own) {
          ownAncestors++;
        }
        if (own != ancestors.contains(n)) {
          ownDiffers++;
          if (ownExamples.size() < 10) {
            ownExamples.add("seed " + seed + " execution " + n.exec() + " keys "
                + Long.toBinaryString(n.keys()));
          }
        }
      }
      for (Node n : ancestors) {
        if (parent.containsKey(n) && n.keys() != 1L) {
          Exec w = all.get(n.exec());
          boolean someMaximal = false;
          for (Node p : preds.get(n)) {
            long k = n.keys() & ~p.keys();
            someMaximal |= (w.hbOf(Long.numberOfTrailingZeros(k)) & n.keys()) == 0;
          }
          if (!someMaximal) {
            ancestorCores++;
          }
        }
        for (Node t : succs.get(n)) {
          ancestorSuccessors++;
          if (ancestors.contains(t) && n.equals(parent.get(t))) {
            ancestorChildren++;
          }
        }
      }
      // Predecessors of reachable graphs.
      for (Node n : reach) {
        if (n.keys() == 1L) {
          continue;
        }
        needParent++;
        boolean bad = false;
        Node largest = null;
        Node smallest = null;
        Exec w = all.get(n.exec());
        boolean someMaximal = false;
        for (Node p : preds.get(n)) {
          long k = n.keys() & ~p.keys();
          int key = Long.numberOfTrailingZeros(k);
          boolean maximal = (w.hbOf(key) & n.keys()) == 0;
          boolean isRead = (w.reads & k) != 0;
          int kind = (maximal ? 0 : 2) + (isRead ? 1 : 0);
          predecessorKinds[kind]++;
          someMaximal |= maximal;
          if (!reach.contains(p)) {
            unreachablePredecessors++;
            unreachableKinds[kind]++;
            bad = true;
            if (show) {
              System.out.println("graph execution " + n.exec() + " keys "
                  + Long.toBinaryString(n.keys()) + ": unreachable predecessor execution "
                  + p.exec() + " without key " + key + (isRead ? " (read" : " (write")
                  + (maximal ? ", maximal)" : ", not maximal)"));
            }
          }
          if (largest == null || Long.compareUnsigned(k, n.keys() & ~largest.keys()) > 0) {
            largest = p;
          }
          if (smallest == null || Long.compareUnsigned(k, n.keys() & ~smallest.keys()) < 0) {
            smallest = p;
          }
        }
        if (!someMaximal) {
          noMaximalPredecessor++;
        }
        if (bad) {
          graphsWithUnreachablePredecessor++;
          if (predecessorExamples.size() < 10) {
            predecessorExamples.add("seed " + seed + " execution " + n.exec() + " keys "
                + Long.toBinaryString(n.keys()));
          }
        }
        if (largest == null || !reach.contains(largest)) {
          largestKeyFails++;
        }
        if (smallest == null || !reach.contains(smallest)) {
          smallestKeyFails++;
        }
      }
    }
    System.out.println("programs without synchronization actions, search complete: " + complete);
    System.out.println("  reachable stage states: " + stageStates);
    System.out.println("  consistent committed graphs: " + consistent);
    System.out.println("  committed graphs with a second witness: " + severalWitnesses);
    System.out.println("  reachable committed graphs: " + reachableGraphs);
    System.out.println("  steps between consistent committed graphs: " + steps);
    System.out.println("  valid executions: " + valid);
    System.out.println("  valid, no reachable complete committed graph: " + validNoGraph);
    System.out.println("  reachable complete committed graph, not valid: " + graphNotValid);
    System.out.println("  reachable committed graphs, not initial: " + needParent);
    System.out.println("  unreachable predecessors of reachable graphs: "
        + unreachablePredecessors + " (graphs: " + graphsWithUnreachablePredecessor + ")");
    String[] kind = {"maximal write", "maximal read", "other write", "other read"};
    for (int i = 0; i < 4; i++) {
      System.out.println("    removed key is a " + kind[i] + ": " + predecessorKinds[i]
          + " predecessors, unreachable " + unreachableKinds[i]);
    }
    System.out.println("  reachable graphs without a predecessor that removes a maximal key: "
        + noMaximalPredecessor);
    System.out.println("  predecessor without the largest key is unreachable: " + largestKeyFails);
    System.out.println("  parent rule (largest maximal key, else largest key of a reachable"
        + " predecessor) fails: " + parentFails);
    System.out.println("  cores (no predecessor removes a maximal key): " + cores
        + ", their predecessors: " + corePredecessors + ", unreachable: "
        + coreUnreachablePredecessors);
    System.out.println("  ancestors of complete graphs: " + ancestorGraphs + ", cores among them: "
        + ancestorCores);
    System.out.println("  graphs that are ancestors of their own completion: " + ownAncestors
        + "; ancestors that are not, or the converse: " + ownDiffers + " " + ownExamples);
    System.out.println("  successors of ancestors: " + ancestorSuccessors
        + ", of which children that are ancestors: " + ancestorChildren);
    System.out.println("  predecessor without the smallest key is unreachable: "
        + smallestKeyFails);
    System.out.println("second witness: " + witnessExamples);
    System.out.println("valid and reachable complete graph differ: " + validExamples);
    System.out.println("unreachable predecessor: " + predecessorExamples);
  }
}
