package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Enumerates all consistent executions of a program under the happens-before model of the Java
 * Language Specification (third edition, section 17.4.5 to 17.4.7), restricted to plain and
 * volatile accesses.
 *
 * <p>An execution is a full execution graph (events and a reads-from function) with a
 * synchronization order: a total order on the volatile accesses that contains the program order.
 * A volatile write synchronizes with every later volatile read of the same location, and
 * happens-before is the transitive closure of program order and synchronizes-with.
 *
 * <p>A thread may be started by another thread ({@link Stmt.Start}) and joined by it
 * ({@link Stmt.Join}). Such a thread has events only if its start event occurs; its events begin
 * with a first-action event and end with a last-action event. The start event synchronizes with
 * the first action, and the last action with every join event. The synchronization order is on
 * the volatile accesses only and has to contain the order these edges and the program order
 * induce on them.
 *
 * <p>A block {@link Stmt.Sync} gives a lock event and an unlock event. A block is outermost if
 * it is not inside a block of the same monitor. The synchronization order is then on the
 * volatile accesses and the lock events of the outermost blocks. For two of these lock events
 * of one monitor, the unlock event of the earlier block comes before the later lock event; the
 * order must be acyclic together with these pairs, the thread edges and the program order
 * (then no lock event of another thread lies between the two events of an outermost block of
 * its monitor). An unlock event synchronizes with every later lock event of its monitor.
 *
 * <p>A lock attempt {@link Stmt.Try} gives a lock event, or a failure event. A combination of
 * runs with a failure event is expanded from the definition: all total orders on the volatile
 * accesses, the lock and unlock events of the outermost blocks and the failure events are
 * enumerated; an order is kept if it contains the program order and the thread edges, no lock
 * event of a monitor lies between the two events of an outermost block of it, and every failure
 * event lies between the two events of an outermost block of its monitor in another thread.
 * The synchronization order of the execution is the kept order without the unlock and failure
 * events; two kept orders that agree on it give the same execution. A failure event has no
 * synchronizes-with edge.
 *
 * <p>A {@link Stmt.Wait} gives unlock events and, later, lock events; {@link Stmt.Notify} and
 * {@link Stmt.NotifyAll} give notification events, which have no synchronizes-with edge. A
 * combination of runs with such events is expanded from the definition in the same way, with
 * the notification events in the enumerated orders. An order is kept if, in addition, the wait
 * sets can be followed along it: the last unlock event of a wait puts its thread into the wait
 * set of the monitor, a notification of one thread removes one thread of a nonempty wait set
 * (any), a notification of all threads empties it, and the first lock event after a wait needs
 * that its thread has been removed. If a run ends inside a wait, the order is kept only if,
 * whichever threads the notifications remove, at the end that thread is still in the wait set
 * or another thread is inside the monitor.
 *
 * <p>The execution is consistent if
 *
 * <ul>
 *   <li>no read happens-before the write it reads from;
 *   <li>no other write of the same location lies happens-before-between a read and its source;
 *   <li>no read precedes its source in the synchronization order;
 *   <li>no other volatile write of the same location lies between a volatile read and its source
 *       in the synchronization order.
 * </ul>
 *
 * <p>The reads-from relation may be cyclic with program order: a value may justify itself. The
 * enumeration therefore ranges over all values a read may receive, not only over values computed
 * along an acyclic order.
 */
public final class Executions {

  private final Program program;
  private final int omega;
  private final int threads;
  private final int locs;
  private final Map<String, Integer> keys;
  private final List<Exec> all = new ArrayList<>();
  private List<List<ThreadRun>> runs;
  private List<Map<Long, int[]>> writersOf;
  /** For each thread, the thread that starts it, or -1. */
  private final int[] parent;
  /**
   * In the combination of runs being expanded: for each lock event of an outermost block, its
   * unlock event.
   */
  private int[] unlockOf;

  /**
   * In the combination of runs being expanded: for each lock and unlock event, the lock event of
   * the outermost block of its monitor that contains it.
   */
  private int[] outerOf;

  /** Whether executions with threads that end before a command are enumerated. */
  private boolean blocked;

  private Executions(Program program, int omega, Map<String, Integer> keys) {
    this.keys = keys;
    this.program = program;
    this.omega = omega;
    this.threads = program.threads().size();
    this.locs = program.locs().size();
    this.parent = Threads.parents(program);
    keys.put("init", 0);
  }

  /**
   * Enumerates the consistent executions of {@code program} over {@code omega}-bit values.
   *
   * @throws IllegalArgumentException if the program has more than 63 distinct keys or an
   *     execution has more than 63 events
   */
  public static List<Exec> enumerate(Program program, int omega) {
    return enumerate(program, omega, new HashMap<>());
  }

  /**
   * As {@link #enumerate(Program, int)}; the numbering of the keys is written to {@code keys}
   * (the name of a key is {@code thread:type:location:rank}), so that other generators of
   * executions of the same program can use the same numbers.
   */
  static List<Exec> enumerate(Program program, int omega, Map<String, Integer> keys) {
    return enumerate(program, omega, keys, false);
  }

  /**
   * As {@link #enumerate(Program, int)}. With {@code blocked} the executions in which threads
   * end before a command they cannot execute are enumerated too. A thread ends there if it
   * stands before a block of a monitor that another thread is inside at its end, or before the
   * join of a thread that is not finished; every other thread is finished. Such a thread has no
   * event for that command and, if it is started by another thread, no last-action event. A
   * block without unlock event is the last block of its monitor in the synchronization order.
   */
  public static List<Exec> enumerate(Program program, int omega, boolean blocked) {
    return enumerate(program, omega, new HashMap<>(), blocked);
  }

  static List<Exec> enumerate(
      Program program, int omega, Map<String, Integer> keys, boolean blocked) {
    Executions e = new Executions(program, omega, keys);
    e.blocked = blocked;
    e.computeRuns();
    e.join();
    return e.all;
  }

  private static long pair(int loc, int val) {
    return ((long) loc << 32) | (val & 0xffffffffL);
  }

  /**
   * Computes the runs of every thread. The values a read may receive are narrowed to the greatest
   * set that is closed under "is the initial value or is written by some run": start from all values and remove
   * values no run can write, until nothing changes. Every value read in an execution is in this
   * set.
   */
  private void computeRuns() {
    int lo = -(1 << (omega - 1));
    int hi = (1 << (omega - 1)) - 1;
    int[] full = new int[hi - lo + 1];
    for (int i = 0; i < full.length; i++) {
      full[i] = lo + i;
    }
    int[][] answers = new int[locs][];
    Arrays.fill(answers, full);
    while (true) {
      List<List<ThreadRun>> current = new ArrayList<>();
      List<TreeSet<Integer>> written = new ArrayList<>();
      for (int x = 0; x < locs; x++) {
        TreeSet<Integer> s = new TreeSet<>();
        s.add(Expr.norm(program.initial()[x], omega));
        written.add(s);
      }
      for (int t = 0; t < threads; t++) {
        List<ThreadRun> rs =
            ThreadRun.enumerate(program.threads().get(t), answers, omega, parent[t] >= 0, blocked);
        current.add(rs);
        for (ThreadRun r : rs) {
          for (int i = 0; i < r.size(); i++) {
            if (ThreadRun.isWrite(r.typ[i])) {
              written.get(r.loc[i]).add(r.wr[i]);
            }
          }
        }
      }
      boolean changed = false;
      for (int x = 0; x < locs; x++) {
        if (written.get(x).size() != answers[x].length) {
          changed = true;
          answers[x] = written.get(x).stream().mapToInt(Integer::intValue).toArray();
        }
      }
      if (!changed) {
        runs = current;
        break;
      }
    }
    writersOf = new ArrayList<>();
    for (int t = 0; t < threads; t++) {
      Map<Long, List<Integer>> index = new HashMap<>();
      List<ThreadRun> rs = runs.get(t);
      for (int i = 0; i < rs.size(); i++) {
        ThreadRun r = rs.get(i);
        Set<Long> seen = new HashSet<>();
        for (int j = 0; j < r.size(); j++) {
          if (ThreadRun.isWrite(r.typ[j]) && seen.add(pair(r.loc[j], r.wr[j]))) {
            index.computeIfAbsent(pair(r.loc[j], r.wr[j]), k -> new ArrayList<>()).add(i);
          }
        }
      }
      Map<Long, int[]> compact = new HashMap<>();
      index.forEach((k, v) -> compact.put(k, v.stream().mapToInt(Integer::intValue).toArray()));
      writersOf.add(compact);
    }
  }

  /**
   * Combines one run per thread such that every value read is the initial value or written by some chosen run,
   * and expands each combination into executions. The search is driven by the reads that are not
   * yet supported: it branches over the runs of the remaining threads that write the missing
   * value.
   */
  private void join() {
    int[] chosen = new int[threads];
    Arrays.fill(chosen, -1);
    joinRec(chosen, new HashSet<>());
  }

  /**
   * The threads known not to run under a partial choice of runs: a thread started by another
   * thread whose chosen run has no start event for it, or which does not run itself.
   */
  private boolean[] absent(int[] chosen) {
    boolean[] absent = new boolean[threads];
    for (int t = 0; t < threads; t++) {
      if (parent[t] < 0 || chosen[parent[t]] < 0 && !absent[parent[t]]) {
        continue;
      }
      absent[t] = true;
      if (!absent[parent[t]]) {
        ThreadRun p = runs.get(parent[t]).get(chosen[parent[t]]);
        for (int i = 0; i < p.size(); i++) {
          absent[t] &= !(p.typ[i] == ThreadRun.S && p.loc[i] == t);
        }
      }
    }
    return absent;
  }

  private void joinRec(int[] chosen, Set<String> emitted) {
    boolean[] absent = absent(chosen);
    long need = firstUnsupported(chosen, absent);
    if (need != Long.MIN_VALUE) {
      for (int t = 0; t < threads; t++) {
        if (chosen[t] >= 0 || absent[t]) {
          continue;
        }
        int[] candidates = writersOf.get(t).get(need);
        if (candidates == null) {
          continue;
        }
        for (int r : candidates) {
          chosen[t] = r;
          joinRec(chosen, emitted);
        }
        chosen[t] = -1;
      }
      return;
    }
    int next = -1;
    for (int t = 0; t < threads; t++) {
      if (chosen[t] < 0) {
        next = t;
        break;
      }
    }
    if (next < 0) {
      // A thread that does not run is represented by its first run only.
      int[] effective = chosen.clone();
      for (int t = 0; t < threads; t++) {
        if (absent[t]) {
          if (chosen[t] != 0) {
            return;
          }
          effective[t] = -1;
        }
      }
      if (emitted.add(Arrays.toString(effective))) {
        expand(effective);
      }
      return;
    }
    for (int r = 0; r < (absent[next] ? 1 : runs.get(next).size()); r++) {
      chosen[next] = r;
      joinRec(chosen, emitted);
    }
    chosen[next] = -1;
  }

  /** Returns a (location, value) pair read but not written by the chosen runs, if any. */
  private long firstUnsupported(int[] chosen, boolean[] absent) {
    Set<Long> written = new HashSet<>();
    for (int t = 0; t < threads; t++) {
      if (chosen[t] < 0 || absent[t]) {
        continue;
      }
      ThreadRun r = runs.get(t).get(chosen[t]);
      for (int i = 0; i < r.size(); i++) {
        if (ThreadRun.isWrite(r.typ[i])) {
          written.add(pair(r.loc[i], r.wr[i]));
        }
      }
    }
    for (int t = 0; t < threads; t++) {
      if (chosen[t] < 0 || absent[t]) {
        continue;
      }
      ThreadRun r = runs.get(t).get(chosen[t]);
      for (int i = 0; i < r.size(); i++) {
        if (ThreadRun.isRead(r.typ[i])
            && r.rd[i] != Expr.norm(program.initial()[r.loc[i]], omega)
            && !written.contains(pair(r.loc[i], r.rd[i]))) {
          return pair(r.loc[i], r.rd[i]);
        }
      }
    }
    return Long.MIN_VALUE;
  }

  /**
   * Whether no thread of a combination of runs can go on: a run that ends before a block needs
   * another run that ends inside a block of that monitor, a run that ends before a join needs
   * an unfinished run of the joined thread, and a join event needs a finished run of the joined
   * thread.
   */
  private boolean terminal(ThreadRun[] rs) {
    for (int t = 0; t < threads; t++) {
      ThreadRun r = rs[t];
      for (int i = 0; i < r.size(); i++) {
        if (r.typ[i] == ThreadRun.J && rs[r.loc[i]].stop != ThreadRun.FINISHED) {
          return false;
        }
      }
      if (r.stop == ThreadRun.AT_JOIN && rs[r.stopAt].stop == ThreadRun.FINISHED) {
        return false;
      }
      if (r.stop == ThreadRun.AT_LOCK) {
        boolean held = false;
        for (int u = 0; u < threads; u++) {
          held |= u != t && (rs[u].held() & (1L << r.stopAt)) != 0;
        }
        if (!held) {
          return false;
        }
      }
    }
    return true;
  }

  /** Expands one combination of runs into all its consistent executions. */
  private void expand(int[] chosen) {
    ThreadRun[] rs = new ThreadRun[threads];
    int n = 1;
    for (int t = 0; t < threads; t++) {
      rs[t] = chosen[t] < 0 ? ThreadRun.of(List.of(), Map.of()) : runs.get(t).get(chosen[t]);
      n += rs[t].size();
    }
    if (n > 63) {
      throw new IllegalArgumentException("more than 63 events in one execution");
    }
    if (!terminal(rs)) {
      return;
    }
    int[] tid = new int[n];
    int[] typ = new int[n];
    int[] loc = new int[n];
    int[] rd = new int[n];
    int[] wr = new int[n];
    int[] keyOf = new int[n];
    tid[0] = -1;
    typ[0] = ThreadRun.W;
    loc[0] = -1;
    int e = 1;
    List<List<Integer>> syncByThread = new ArrayList<>();
    List<List<Integer>> allByThread = new ArrayList<>();
    // Whether the combination has failure events, notification events or waits; it is then
    // expanded from the definition.
    boolean attempts = false;
    boolean[] waitEvent = new boolean[n];
    unlockOf = new int[n];
    Arrays.fill(unlockOf, -1);
    outerOf = new int[n];
    for (int t = 0; t < threads; t++) {
      List<Integer> sync = new ArrayList<>();
      List<Integer> ordered = new ArrayList<>();
      int[] depth = new int[64];
      int[] outer = new int[64];
      Map<String, Integer> rank = new HashMap<>();
      for (int i = 0; i < rs[t].size(); i++, e++) {
        tid[e] = t;
        typ[e] = rs[t].typ[i];
        loc[e] = rs[t].loc[i];
        rd[e] = rs[t].rd[i];
        wr[e] = rs[t].wr[i];
        waitEvent[e] = rs[t].wait[i];
        attempts |= waitEvent[e];
        String similar = t + ":" + typ[e] + ":" + loc[e];
        int k = rank.merge(similar, 1, Integer::sum) - 1;
        keyOf[e] = keys.computeIfAbsent(similar + ":" + k, s -> keys.size());
        if (keyOf[e] > 63) {
          throw new IllegalArgumentException("more than 63 keys");
        }
        if (typ[e] == ThreadRun.LOCK) {
          if (depth[loc[e]]++ == 0) {
            outer[loc[e]] = e;
            sync.add(e);
            ordered.add(e);
          }
          outerOf[e] = outer[loc[e]];
        } else if (typ[e] == ThreadRun.UNLOCK) {
          outerOf[e] = outer[loc[e]];
          if (--depth[loc[e]] == 0) {
            unlockOf[outerOf[e]] = e;
            ordered.add(e);
          }
        } else if (typ[e] == ThreadRun.FAIL
            || typ[e] == ThreadRun.NOTIFY
            || typ[e] == ThreadRun.NOTIFY_ALL) {
          attempts = true;
          ordered.add(e);
        } else if (ThreadRun.isAccess(typ[e]) && program.isVolatile()[loc[e]]) {
          sync.add(e);
          ordered.add(e);
        }
      }
      syncByThread.add(sync);
      allByThread.add(ordered);
    }
    long[] po = new long[n];
    for (int x = 0; x < n; x++) {
      for (int y = 1; y < n; y++) {
        if (x != y && (x == 0 || (tid[x] == tid[y] && x < y))) {
          po[x] |= 1L << y;
        }
      }
    }
    // Thread edges: a start event to the first action of the started thread, and the last
    // action of a thread to every join of it. They are synchronizes-with edges.
    long[] te = new long[n];
    for (int x = 1; x < n; x++) {
      for (int y = 1; y < n; y++) {
        if (typ[x] == ThreadRun.S && typ[y] == ThreadRun.B && tid[y] == loc[x]
            || typ[x] == ThreadRun.E && typ[y] == ThreadRun.J && loc[y] == tid[x]) {
          te[x] |= 1L << y;
        }
      }
    }
    // Program order with the thread edges, transitively closed.
    long[] epo = new long[n];
    for (int x = 0; x < n; x++) {
      epo[x] = po[x] | te[x];
    }
    for (int k = 0; k < n; k++) {
      for (int x = 0; x < n; x++) {
        if ((epo[x] & (1L << k)) != 0) {
          epo[x] |= epo[k];
        }
      }
    }
    for (int x = 0; x < n; x++) {
      if ((epo[x] & (1L << x)) != 0) {
        throw new IllegalArgumentException("cyclic thread edges");
      }
    }
    int[][] sources = new int[n][];
    for (int r = 1; r < n; r++) {
      if (!ThreadRun.isRead(typ[r])) {
        continue;
      }
      List<Integer> c = new ArrayList<>();
      if (rd[r] == Expr.norm(program.initial()[loc[r]], omega)) {
        c.add(0);
      }
      for (int w = 1; w < n; w++) {
        if (w != r && ThreadRun.isWrite(typ[w]) && loc[w] == loc[r] && wr[w] == rd[r]) {
          c.add(w);
        }
      }
      if (c.isEmpty()) {
        return;
      }
      sources[r] = c.stream().mapToInt(Integer::intValue).toArray();
    }
    List<int[]> all = new ArrayList<>();
    linearize(syncByThread, new int[threads], new ArrayList<>(), all);
    // A synchronization order contains the thread edges: an access of a started thread comes
    // after every access before the start, and before every access after a join.
    List<int[]> orders = new ArrayList<>();
    for (int[] order : all) {
      long[] rel = epo.clone();
      // A block without unlock event has no later block of its monitor.
      boolean ok = true;
      for (int i = 0; i < order.length; i++) {
        if (i + 1 < order.length) {
          rel[order[i]] |= 1L << order[i + 1];
        }
        for (int j = i + 1; j < order.length; j++) {
          if (typ[order[i]] == ThreadRun.LOCK && typ[order[j]] == ThreadRun.LOCK
              && loc[order[i]] == loc[order[j]]) {
            if (unlockOf[order[i]] < 0) {
              ok = false;
            } else {
              rel[unlockOf[order[i]]] |= 1L << order[j];
            }
          }
        }
      }
      for (int k = 0; k < n; k++) {
        for (int x = 0; x < n; x++) {
          if ((rel[x] & (1L << k)) != 0) {
            rel[x] |= rel[k];
          }
        }
      }
      for (int x = 0; x < n; x++) {
        ok &= (rel[x] & (1L << x)) == 0;
      }
      if (ok) {
        orders.add(order);
      }
    }
    if (attempts) {
      orders = ordersWithAttempts(allByThread, epo, tid, typ, loc, waitEvent, rs);
    }
    int[] rf = new int[n];
    Arrays.fill(rf, -1);
    assignSources(1, n, sources, rf, orders, rs, keyOf, tid, typ, loc, rd, wr, po, te);
  }

  /**
   * The synchronization orders of a combination of runs with failure events, notification
   * events or waits, from the definition. {@code byThread} holds, per thread, its volatile
   * accesses, the lock and unlock events that start and end its periods inside a monitor, its
   * failure events and its notification events.
   */
  private List<int[]> ordersWithAttempts(
      List<List<Integer>> byThread,
      long[] epo,
      int[] tid,
      int[] typ,
      int[] loc,
      boolean[] waitEvent,
      ThreadRun[] rs) {
    List<int[]> all = new ArrayList<>();
    linearize(byThread, new int[threads], new ArrayList<>(), all);
    Map<String, int[]> kept = new java.util.LinkedHashMap<>();
    for (int[] order : all) {
      boolean ok = true;
      for (int i = 0; i < order.length && ok; i++) {
        for (int j = i + 1; j < order.length; j++) {
          ok &= (epo[order[j]] & (1L << order[i])) == 0;
        }
      }
      if (!ok) {
        continue;
      }
      int[] holder = new int[64];
      Arrays.fill(holder, -1);
      boolean[] found = new boolean[2];
      histories(order, 0, holder, new long[64], tid, typ, loc, waitEvent, rs, found);
      if (found[0] && !found[1]) {
        List<Integer> reduced = new ArrayList<>();
        for (int e : order) {
          if (typ[e] == ThreadRun.LOCK || ThreadRun.isAccess(typ[e])) {
            reduced.add(e);
          }
        }
        kept.putIfAbsent(reduced.toString(), reduced.stream().mapToInt(Integer::intValue).toArray());
      }
    }
    return new ArrayList<>(kept.values());
  }

  /**
   * Follows an order from position {@code from} with, per monitor, the thread inside it
   * ({@code holder}) and the set of threads in its wait set ({@code waiting}), over all choices
   * of the thread a notification removes. A lock event needs a free monitor, and after a wait
   * a thread that is no longer in the wait set; a failure event needs another thread inside
   * the monitor. Sets {@code found[0]} if some choice reaches the end, and {@code found[1]} if
   * at the end of some such choice a thread whose run ends inside a wait is no longer in the
   * wait set and its monitor is free: that thread can go on, so the combination of runs with
   * this order is not an execution.
   */
  private void histories(
      int[] order,
      int from,
      int[] holder,
      long[] waiting,
      int[] tid,
      int[] typ,
      int[] loc,
      boolean[] waitEvent,
      ThreadRun[] rs,
      boolean[] found) {
    for (int i = from; i < order.length; i++) {
      int e = order[i];
      if (typ[e] == ThreadRun.LOCK) {
        if (holder[loc[e]] >= 0 || waitEvent[e] && (waiting[loc[e]] & (1L << tid[e])) != 0) {
          return;
        }
        holder[loc[e]] = tid[e];
      } else if (typ[e] == ThreadRun.UNLOCK) {
        holder[loc[e]] = -1;
        if (waitEvent[e]) {
          waiting[loc[e]] |= 1L << tid[e];
        }
      } else if (typ[e] == ThreadRun.FAIL) {
        if (holder[loc[e]] < 0 || holder[loc[e]] == tid[e]) {
          return;
        }
      } else if (typ[e] == ThreadRun.NOTIFY_ALL) {
        waiting[loc[e]] = 0;
      } else if (typ[e] == ThreadRun.NOTIFY && waiting[loc[e]] != 0) {
        for (int t = 0; t < threads; t++) {
          if ((waiting[loc[e]] & (1L << t)) != 0) {
            long[] rest = waiting.clone();
            rest[loc[e]] &= ~(1L << t);
            histories(order, i + 1, holder.clone(), rest, tid, typ, loc, waitEvent, rs, found);
          }
        }
        return;
      }
    }
    found[0] = true;
    for (int t = 0; t < threads; t++) {
      if (rs[t].stop == ThreadRun.AT_WAIT
          && holder[rs[t].stopAt] < 0
          && (waiting[rs[t].stopAt] & (1L << t)) == 0) {
        found[1] = true;
      }
    }
  }

  /** Enumerates the interleavings of the per-thread sequences of ordered events. */
  private void linearize(
      List<List<Integer>> byThread, int[] next, List<Integer> prefix, List<int[]> out) {
    boolean done = true;
    for (int t = 0; t < threads; t++) {
      if (next[t] < byThread.get(t).size()) {
        done = false;
        prefix.add(byThread.get(t).get(next[t]));
        next[t]++;
        linearize(byThread, next, prefix, out);
        next[t]--;
        prefix.remove(prefix.size() - 1);
      }
    }
    if (done) {
      out.add(prefix.stream().mapToInt(Integer::intValue).toArray());
    }
  }

  private void assignSources(
      int r,
      int n,
      int[][] sources,
      int[] rf,
      List<int[]> orders,
      ThreadRun[] rs,
      int[] keyOf,
      int[] tid,
      int[] typ,
      int[] loc,
      int[] rd,
      int[] wr,
      long[] po,
      long[] te) {
    if (r == n) {
      for (int[] order : orders) {
        check(n, rf, order, rs, keyOf, tid, typ, loc, rd, wr, po, te);
      }
      return;
    }
    if (sources[r] == null) {
      assignSources(r + 1, n, sources, rf, orders, rs, keyOf, tid, typ, loc, rd, wr, po, te);
      return;
    }
    for (int w : sources[r]) {
      rf[r] = w;
      assignSources(r + 1, n, sources, rf, orders, rs, keyOf, tid, typ, loc, rd, wr, po, te);
    }
    rf[r] = -1;
  }

  /** Checks the four consistency conditions and records the execution if they hold. */
  private void check(
      int n,
      int[] rf,
      int[] order,
      ThreadRun[] rs,
      int[] keyOf,
      int[] tid,
      int[] typ,
      int[] loc,
      int[] rd,
      int[] wr,
      long[] po,
      long[] te) {
    int[] pos = new int[n];
    Arrays.fill(pos, -1);
    for (int i = 0; i < order.length; i++) {
      pos[order[i]] = i;
    }
    long[] so = new long[n];
    long[] sw = te.clone();
    for (int i = 0; i < order.length; i++) {
      int a = order[i];
      for (int j = i + 1; j < order.length; j++) {
        int b = order[j];
        so[a] |= 1L << b;
        if (ThreadRun.isWrite(typ[a]) && ThreadRun.isRead(typ[b]) && loc[a] == loc[b]) {
          sw[a] |= 1L << b;
        }
      }
    }
    // An unlock event synchronizes with every later lock event of its monitor: in its thread
    // by the program order, in another thread by the order of the two outermost blocks.
    int[] at = new int[n];
    for (int i = 0; i < order.length; i++) {
      at[order[i]] = i;
    }
    for (int u = 1; u < n; u++) {
      for (int b = 1; b < n && typ[u] == ThreadRun.UNLOCK; b++) {
        if (typ[b] == ThreadRun.LOCK && loc[b] == loc[u]
            && (tid[b] == tid[u] ? u < b : at[outerOf[u]] < at[outerOf[b]])) {
          sw[u] |= 1L << b;
        }
      }
    }
    long[] hb = new long[n];
    for (int x = 0; x < n; x++) {
      hb[x] = po[x] | sw[x];
    }
    for (int k = 0; k < n; k++) {
      for (int x = 0; x < n; x++) {
        if ((hb[x] & (1L << k)) != 0) {
          hb[x] |= hb[k];
        }
      }
    }
    for (int r = 1; r < n; r++) {
      int src = rf[r];
      if (src < 0) {
        continue;
      }
      if ((hb[r] & (1L << src)) != 0) {
        return;
      }
      boolean sync = pos[r] >= 0;
      if (sync && src != 0 && pos[r] < pos[src]) {
        return;
      }
      for (int w = 1; w < n; w++) {
        if (w == src || w == r || !ThreadRun.isWrite(typ[w]) || loc[w] != loc[r]) {
          continue;
        }
        if ((hb[src] & (1L << w)) != 0 && (hb[w] & (1L << r)) != 0) {
          return;
        }
        if (sync && pos[w] < pos[r] && (src == 0 || pos[src] < pos[w])) {
          return;
        }
      }
    }
    all.add(new Exec(rs, keyOf.clone(), tid, typ, rf.clone(), rd, wr, hb, so, sw));
  }
}
