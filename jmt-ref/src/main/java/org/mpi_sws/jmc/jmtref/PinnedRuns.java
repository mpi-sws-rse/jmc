package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Generates, by running the program, the consistent executions in which a given set of reads
 * (the <em>pinned</em> reads) read given writes with given values and are the only reads whose
 * source is not happens-before-earlier.
 *
 * <p>The generator schedules the volatile accesses one at a time; the schedule is the
 * synchronization order. Between two volatile accesses a thread runs alone. A volatile read
 * receives the value of the last volatile write of its location in the schedule. A plain read
 * that is not pinned branches over the writes of its location that are maximal among its
 * happens-before predecessors; these are known when the read runs, because happens-before enters
 * a thread only at its volatile reads. A pinned read receives the value of its pin; whether the
 * pinned write occurs, writes this value, and is not happens-before-related to the read is
 * checked when the run is complete.
 *
 * <p>A thread started by another thread runs from its start event on: the start event, and
 * the first action of the started thread, are added when the starting thread reaches the start
 * statement, and the started thread then runs up to its first volatile access. A thread at a
 * join statement waits until the joined thread has its last action. Start and join are not
 * scheduled: the synchronization order is on the volatile accesses.
 *
 * <p>A lock event is scheduled like a volatile access, when no other thread is inside a block
 * of the monitor; the unlock event is added when the thread reaches the end of the block and
 * is not scheduled. The lock event of a block inside a block of the same monitor is not
 * scheduled either. Happens-before enters a thread at a lock event from the preceding unlock
 * event of the monitor. A run in which a thread is not finished and nothing can be scheduled
 * is not an execution and is dropped.
 *
 * <p>No value is guessed: the values come from the program and from the pins. Different
 * schedules and different choices give different executions, so no execution is generated
 * twice.
 */
final class PinnedRuns {

  /** A pin: the key of the write read and the value read. */
  record Pin(int source, int value) {}

  private record Cont(List<Stmt> body, int idx, Cont next) {}

  private static final class State {
    int n = 1;
    final int[] tid = new int[64];
    final int[] typ = new int[64];
    final int[] loc = new int[64];
    final int[] rd = new int[64];
    final int[] wr = new int[64];
    final int[] rf = new int[64];
    final int[] key = new int[64];
    final boolean[] pinned = new boolean[64];
    /** For a read pinned by choice (not by the given pins): the key of its write, else -1. */
    final int[] chosen = new int[64];
    int chosenCount;
    /** A committed write received a value different from the required one. */
    boolean dead;
    /** For each event, its happens-before predecessors (as events). */
    final long[] pred = new long[64];
    /** For each event, the targets of its thread edges (as events). */
    final long[] te = new long[64];
    /** For each thread, whether it runs: it is not started by another thread, or was started. */
    boolean[] started;
    /** For each thread started by another thread, its last-action event, or 0. */
    int[] ended;
    /** For each thread, whether it stands at a join statement of an unfinished thread. */
    boolean[] waiting;
    /** For each monitor, the thread inside a block of it, or -1. */
    int[] holder;
    /** For each monitor, its last unlock event, or 0. */
    int[] lastUnlock;
    /** For each monitor, its last lock event. */
    int[] lockEvent;
    /** For each monitor, the number of blocks of it its holder is inside. */
    int[] depth;
    /**
     * For each lock and unlock event, the lock event of the outermost block of its monitor that
     * contains it.
     */
    final int[] outerOf = new int[64];
    final int[] order = new int[64];
    int orderLen;
    /** The keys of the scheduled volatile accesses. */
    long scheduled;
    Cont[] cont;
    List<Map<String, Integer>> env = new ArrayList<>();
    List<Map<String, Integer>> rank = new ArrayList<>();
    int[] last;

    State copy() {
      State s = new State();
      s.n = n;
      for (int[][] pair : new int[][][] {
        {tid, s.tid}, {typ, s.typ}, {loc, s.loc}, {rd, s.rd}, {wr, s.wr}, {rf, s.rf},
        {key, s.key}, {order, s.order}, {chosen, s.chosen}, {outerOf, s.outerOf}
      }) {
        System.arraycopy(pair[0], 0, pair[1], 0, 64);
      }
      System.arraycopy(pinned, 0, s.pinned, 0, 64);
      System.arraycopy(pred, 0, s.pred, 0, 64);
      System.arraycopy(te, 0, s.te, 0, 64);
      s.started = started.clone();
      s.ended = ended.clone();
      s.waiting = waiting.clone();
      s.holder = holder.clone();
      s.depth = depth.clone();
      s.lastUnlock = lastUnlock.clone();
      s.lockEvent = lockEvent.clone();
      s.orderLen = orderLen;
      s.scheduled = scheduled;
      s.chosenCount = chosenCount;
      s.dead = dead;
      s.cont = cont.clone();
      s.last = last.clone();
      for (int t = 0; t < env.size(); t++) {
        s.env.add(new HashMap<>(env.get(t)));
        s.rank.add(new HashMap<>(rank.get(t)));
      }
      return s;
    }
  }

  private final Program program;
  private final int omega;
  private final Map<String, Integer> keys;
  private final Map<Integer, Pin> pins;
  private final int threads;
  /** For each thread, the thread that starts it, or -1. */
  private final int[] parent;
  private final List<Exec> out = new ArrayList<>();
  /** Extension mode: the execution whose reads may be pinned by choice, or null. */
  private Exec base;
  /** Extension mode: the keys whose reads keep their sources and whose writes keep values. */
  private long committed;
  /** Extension mode: the greatest number of reads pinned by choice. */
  private int maxChosen;
  /** Extension mode: for each location, the non-initial writes of {@code base} (keys). */
  private Map<Integer, List<Integer>> writesAt;
  /**
   * If not null: only schedules that agree with the synchronization order of this execution
   * on the volatile accesses they have in common with it.
   */
  private Exec orderBase;
  /**
   * If true, {@code orderBase} restricts less: a volatile read that is an action of it may
   * follow a volatile write that is an action of it only if the two synchronize in it.
   */
  private boolean edgesOnly;
  /** The number of complete runs, including those rejected by the final check of the pins. */
  private long runs;

  private PinnedRuns(Program program, int omega, Map<String, Integer> keys, Map<Integer, Pin> pins) {
    this.program = program;
    this.omega = omega;
    this.keys = keys;
    this.pins = pins;
    this.threads = program.threads().size();
    this.parent = Threads.parents(program);
  }

  /**
   * The executions of {@code program} that realize {@code pins}.
   *
   * @param keys the numbering of the keys; new keys are added
   * @param pins for each pinned read (a key), its pin
   * @param runs if not null, {@code runs[0]} is increased by the number of complete runs
   */
  static List<Exec> generate(
      Program program, int omega, Map<String, Integer> keys, Map<Integer, Pin> pins, long[] runs) {
    return generate(program, omega, keys, pins, null, false, runs);
  }

  /**
   * As {@link #generate(Program, int, Map, Map, long[])}, restricted to the executions whose
   * synchronization order agrees with that of {@code orderBase} on the common volatile accesses
   * (no restriction if it is null); with {@code edgesOnly}, restricted less: a common volatile
   * read follows a common volatile write of its location only if they synchronize in
   * {@code orderBase}.
   */
  static List<Exec> generate(
      Program program, int omega, Map<String, Integer> keys, Map<Integer, Pin> pins,
      Exec orderBase, boolean edgesOnly, long[] runs) {
    PinnedRuns g = new PinnedRuns(program, omega, keys, pins);
    g.edgesOnly = edgesOnly;
    g.orderBase = orderBase;
    g.begin();
    if (runs != null) {
      runs[0] += g.runs;
    }
    return g.out;
  }

  /**
   * The <em>extensions</em> of an execution {@code base}: the executions in which the
   * unjustified reads of {@code base} keep their sources and values, between 1 and
   * {@code maxChosen} further reads of {@code base} outside {@code committed} are unjustified
   * and read writes of {@code base} with the values these writes have in {@code base}, and
   * every write in {@code committed} has its value of {@code base}. One search: a plain read
   * branches over its justified sources and over the writes of {@code base} of its location;
   * a run is abandoned when a committed write receives another value.
   *
   * @param locOf the location of each key
   * @param sameOrder whether only the extensions are wanted whose synchronization order
   *     agrees with that of {@code base} on the common volatile accesses
   */
  static List<Exec> extensions(
      Program program, int omega, Map<String, Integer> keys, Exec base, long committed,
      int maxChosen, int[] locOf, boolean sameOrder, boolean edgesOnly, long[] runs) {
    PinnedRuns g = new PinnedRuns(program, omega, keys, pinsOf(base));
    g.edgesOnly = edgesOnly;
    g.orderBase = sameOrder || edgesOnly ? base : null;
    g.base = base;
    g.committed = committed;
    g.maxChosen = maxChosen;
    g.writesAt = new HashMap<>();
    for (long m = base.writes & ~1L; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      g.writesAt.computeIfAbsent(locOf[k], x -> new ArrayList<>()).add(k);
    }
    g.begin();
    if (runs != null) {
      runs[0] += g.runs;
    }
    return g.out;
  }

  private void begin() {
    State s = new State();
    s.tid[0] = -1;
    s.typ[0] = ThreadRun.W;
    s.loc[0] = -1;
    s.rf[0] = -1;
    Arrays.fill(s.chosen, -1);
    s.cont = new Cont[threads];
    s.last = new int[threads];
    s.started = new boolean[threads];
    s.ended = new int[threads];
    s.waiting = new boolean[threads];
    int monitors = Threads.monitors(program);
    s.holder = new int[monitors];
    Arrays.fill(s.holder, -1);
    s.depth = new int[monitors];
    s.lastUnlock = new int[monitors];
    s.lockEvent = new int[monitors];
    for (int t = 0; t < threads; t++) {
      s.started[t] = parent[t] < 0;
      s.cont[t] = new Cont(program.threads().get(t), 0, null);
      s.env.add(new HashMap<>());
      s.rank.add(new HashMap<>());
    }
    start(s, 0);
  }

  /** Runs the threads from {@code t} on up to their first volatile access, then schedules. */
  private void start(State s, int t) {
    if (t == threads) {
      schedule(s);
    } else if (parent[t] >= 0) {
      // A thread started by another thread runs when its start statement is reached.
      start(s, t + 1);
    } else {
      runThread(s, t, s2 -> start(s2, t + 1));
    }
  }

  /**
   * Every thread is finished, not started, waits at a join for an unfinished thread, or stands
   * before a volatile access: choose the next access.
   */
  private void schedule(State s) {
    if (s.dead) {
      return;
    }
    boolean done = true;
    for (int t = 0; t < threads; t++) {
      if (s.started[t] && s.cont[t] != null && !s.waiting[t] && !atHeldMonitor(s, t)) {
        done = false;
        State s2 = s.copy();
        syncStep(s2, t);
        runThread(s2, t, this::schedule);
      }
    }
    if (done) {
      for (int t = 0; t < threads; t++) {
        if (s.started[t] && s.cont[t] != null) {
          return;
        }
      }
      finish(s);
    }
  }

  /** Whether thread {@code t} stands before a block whose monitor another thread holds. */
  private static boolean atHeldMonitor(State s, int t) {
    Cont c = s.cont[t];
    return c.body.get(c.idx) instanceof Stmt.Sync y
        && s.holder[y.monitor()] >= 0
        && s.holder[y.monitor()] != t;
  }

  private Integer peekKey(State s, int t, int typ, int loc) {
    String similar = t + ":" + typ + ":" + loc;
    return keys.get(similar + ":" + s.rank.get(t).getOrDefault(similar, 0));
  }

  private int addEvent(State s, int t, int typ, int loc, int rd, int wr, int rf, boolean pinned) {
    if (s.n > 62) {
      throw new IllegalArgumentException("more than 63 events in one execution");
    }
    int e = s.n++;
    String similar = t + ":" + typ + ":" + loc;
    int k = s.rank.get(t).merge(similar, 1, Integer::sum) - 1;
    s.key[e] = keys.computeIfAbsent(similar + ":" + k, x -> keys.size());
    if (s.key[e] > 63) {
      throw new IllegalArgumentException("more than 63 keys");
    }
    s.tid[e] = t;
    s.typ[e] = typ;
    s.loc[e] = loc;
    s.rd[e] = rd;
    s.wr[e] = wr;
    s.rf[e] = rf;
    s.pinned[e] = pinned;
    s.chosen[e] = -1;
    if (base != null && ThreadRun.isWrite(typ) && (committed & (1L << s.key[e])) != 0
        && (base.eventOf[s.key[e]] < 0 || base.value[base.eventOf[s.key[e]]] != wr)) {
      s.dead = true;
    }
    s.pred[e] = s.pred[s.last[t]] | (1L << s.last[t]) | 1L;
    s.last[t] = e;
    return e;
  }

  private int initial(int loc) {
    return Expr.norm(program.initial()[loc], omega);
  }

  /** Runs thread {@code t} up to its next volatile access or its end; branches at plain reads. */
  private void runThread(State s, int t, Consumer<State> k) {
    if (s.dead) {
      return;
    }
    Cont c = s.cont[t];
    Map<String, Integer> env = s.env.get(t);
    Expr.Env lookup = (tid, reg) -> env.getOrDefault(reg, 0);
    while (true) {
      if (c == null) {
        s.cont[t] = null;
        if (parent[t] >= 0) {
          s.ended[t] = addEvent(s, t, ThreadRun.E, -1, 0, 0, -1, false);
          if (s.waiting[parent[t]]) {
            // The thread that starts this one waits: it continues now, if it waits for this
            // thread, and otherwise stops again at its join statement.
            s.waiting[parent[t]] = false;
            runThread(s, parent[t], k);
            return;
          }
        }
        k.accept(s);
        return;
      }
      if (c.idx == c.body.size()) {
        c = c.next;
        continue;
      }
      Stmt st = c.body.get(c.idx);
      Cont rest = new Cont(c.body, c.idx + 1, c.next);
      if (st instanceof Stmt.Assign a) {
        env.put(a.reg(), a.expr().eval(lookup, omega));
        c = rest;
      } else if (st instanceof Stmt.If f) {
        boolean taken = f.cond().eval(lookup, omega) != 0;
        c = new Cont(taken ? f.thenBranch() : f.elseBranch(), 0, rest);
      } else if (st instanceof Stmt.Start x) {
        int u = x.thread();
        if (s.started[u]) {
          throw new IllegalArgumentException("thread " + u + " is started twice");
        }
        int e = addEvent(s, t, ThreadRun.S, u, 0, 0, -1, false);
        s.started[u] = true;
        int b = addEvent(s, u, ThreadRun.B, -1, 0, 0, -1, false);
        s.pred[b] |= s.pred[e] | (1L << e);
        s.te[e] |= 1L << b;
        s.cont[t] = rest;
        // The started thread runs up to its first volatile access, then this thread goes on.
        runThread(s, u, s2 -> runThread(s2, t, k));
        return;
      } else if (st instanceof Stmt.Join x) {
        int u = x.thread();
        if (!s.started[u]) {
          throw new IllegalArgumentException("thread " + u + " is joined, not started");
        }
        if (s.ended[u] == 0) {
          s.waiting[t] = true;
          s.cont[t] = c;
          k.accept(s);
          return;
        }
        int e = addEvent(s, t, ThreadRun.J, u, 0, 0, -1, false);
        s.pred[e] |= s.pred[s.ended[u]] | (1L << s.ended[u]);
        s.te[s.ended[u]] |= 1L << e;
        c = rest;
      } else if (st instanceof Stmt.Sync y && s.holder[y.monitor()] == t) {
        // A block inside a block of the same monitor: its lock event is not scheduled.
        int e = addEvent(s, t, ThreadRun.LOCK, y.monitor(), 0, 0, -1, false);
        s.outerOf[e] = s.lockEvent[y.monitor()];
        s.depth[y.monitor()]++;
        c = new Cont(y.body(), 0, new Cont(List.of(new Stmt.Unlock(y.monitor())), 0, rest));
      } else if (st instanceof Stmt.Sync) {
        s.cont[t] = c;
        k.accept(s);
        return;
      } else if (st instanceof Stmt.Unlock y) {
        int e = addEvent(s, t, ThreadRun.UNLOCK, y.monitor(), 0, 0, -1, false);
        s.outerOf[e] = s.lockEvent[y.monitor()];
        if (--s.depth[y.monitor()] == 0) {
          s.holder[y.monitor()] = -1;
        }
        s.lastUnlock[y.monitor()] = e;
        c = rest;
      } else if (st instanceof Stmt.Store w) {
        if (program.isVolatile()[w.loc()]) {
          s.cont[t] = c;
          k.accept(s);
          return;
        }
        addEvent(s, t, ThreadRun.W, w.loc(), 0, w.expr().eval(lookup, omega), -1, false);
        c = rest;
      } else if (st instanceof Stmt.Try) {
        throw new UnsupportedOperationException("lock attempt");
      } else if (st instanceof Stmt.Wait || st instanceof Stmt.Notify || st instanceof Stmt.NotifyAll) {
        throw new UnsupportedOperationException("wait or notification");
      } else {
        boolean cax = st instanceof Stmt.Cax;
        int loc = cax ? ((Stmt.Cax) st).loc() : ((Stmt.Load) st).loc();
        if (program.isVolatile()[loc]) {
          s.cont[t] = c;
          k.accept(s);
          return;
        }
        String reg = cax ? ((Stmt.Cax) st).reg() : ((Stmt.Load) st).reg();
        int expected = cax ? ((Stmt.Cax) st).expected().eval(lookup, omega) : 0;
        int update = cax ? ((Stmt.Cax) st).update().eval(lookup, omega) : 0;
        // Options: {type, value, source event or -1 for a pinned read}.
        List<int[]> options = new ArrayList<>();
        long before = s.pred[s.last[t]] | (1L << s.last[t]) | 1L;
        long writes = 0;
        for (int w = 1; w < s.n; w++) {
          if ((before & (1L << w)) != 0 && ThreadRun.isWrite(s.typ[w]) && s.loc[w] == loc) {
            writes |= 1L << w;
          }
        }
        List<int[]> justified = new ArrayList<>();
        if (writes == 0) {
          justified.add(new int[] {0, initial(loc)});
        }
        for (long m = writes; m != 0; m &= m - 1) {
          int w = Long.numberOfTrailingZeros(m);
          boolean maximal = true;
          for (long m2 = writes; m2 != 0; m2 &= m2 - 1) {
            maximal &= (s.pred[Long.numberOfTrailingZeros(m2)] & (1L << w)) == 0;
          }
          if (maximal) {
            justified.add(new int[] {w, s.wr[w]});
          }
        }
        for (int[] j : justified) {
          int typ = cax && j[1] == expected ? ThreadRun.U : ThreadRun.R;
          Integer key = peekKey(s, t, typ, loc);
          if (key == null || !pins.containsKey(key)) {
            options.add(new int[] {typ, j[1], j[0]});
          }
        }
        for (int typ : cax ? new int[] {ThreadRun.R, ThreadRun.U} : new int[] {ThreadRun.R}) {
          Integer key = peekKey(s, t, typ, loc);
          Pin pin = key == null ? null : pins.get(key);
          if (pin != null && (!cax || (typ == ThreadRun.U) == (pin.value() == expected))) {
            options.add(new int[] {typ, pin.value(), -1});
          }
        }
        // Extension mode: pin the read by choice to a write of the base execution.
        if (base != null && s.chosenCount < maxChosen) {
          for (int w : writesAt.getOrDefault(loc, List.of())) {
            int v = base.value[base.eventOf[w]];
            int typ = cax && v == expected ? ThreadRun.U : ThreadRun.R;
            Integer key = peekKey(s, t, typ, loc);
            if (key != null && key != w && !pins.containsKey(key)
                && (base.reads & ~committed & (1L << key)) != 0) {
              options.add(new int[] {typ, v, -2 - w});
            }
          }
        }
        for (int[] o : options) {
          State s2 = s.copy();
          s2.env.get(t).put(reg, o[1]);
          int e =
              addEvent(s2, t, o[0], loc, o[1], o[0] == ThreadRun.U ? update : 0, o[2], o[2] < 0);
          if (o[2] <= -2) {
            s2.chosen[e] = -2 - o[2];
            s2.chosenCount++;
          }
          s2.cont[t] = rest;
          runThread(s2, t, k);
        }
        return;
      }
    }
  }

  /** Performs the volatile access or the lock event thread {@code t} stands before. */
  private void syncStep(State s, int t) {
    Cont c = s.cont[t];
    Map<String, Integer> env = s.env.get(t);
    Expr.Env lookup = (tid, reg) -> env.getOrDefault(reg, 0);
    Stmt st = c.body.get(c.idx);
    int e;
    Cont after = new Cont(c.body, c.idx + 1, c.next);
    if (st instanceof Stmt.Sync y) {
      int m = y.monitor();
      e = addEvent(s, t, ThreadRun.LOCK, m, 0, 0, -1, false);
      if (s.lastUnlock[m] != 0) {
        s.pred[e] |= s.pred[s.lastUnlock[m]] | (1L << s.lastUnlock[m]);
      }
      s.holder[m] = t;
      s.depth[m] = 1;
      s.lockEvent[m] = e;
      s.outerOf[e] = e;
      after = new Cont(y.body(), 0, new Cont(List.of(new Stmt.Unlock(m)), 0, after));
    } else if (st instanceof Stmt.Store w) {
      e = addEvent(s, t, ThreadRun.W, w.loc(), 0, w.expr().eval(lookup, omega), -1, false);
    } else {
      boolean cax = st instanceof Stmt.Cax;
      int loc = cax ? ((Stmt.Cax) st).loc() : ((Stmt.Load) st).loc();
      String reg = cax ? ((Stmt.Cax) st).reg() : ((Stmt.Load) st).reg();
      int expected = cax ? ((Stmt.Cax) st).expected().eval(lookup, omega) : 0;
      int update = cax ? ((Stmt.Cax) st).update().eval(lookup, omega) : 0;
      int src = 0;
      long sync = 0;
      for (int i = 0; i < s.orderLen; i++) {
        int a = s.order[i];
        if (ThreadRun.isWrite(s.typ[a]) && s.loc[a] == loc) {
          src = a;
          sync |= s.pred[a] | (1L << a);
        }
      }
      int v = src == 0 ? initial(loc) : s.wr[src];
      boolean isUpdate = cax && v == expected;
      e = addEvent(s, t, isUpdate ? ThreadRun.U : ThreadRun.R, loc, v, isUpdate ? update : 0,
          src, false);
      s.pred[e] |= sync;
      env.put(reg, v);
    }
    s.order[s.orderLen++] = e;
    if (orderBase != null && !edgesOnly && (orderBase.soOf(s.key[e]) & s.scheduled) != 0) {
      s.dead = true;
    }
    if (orderBase != null && edgesOnly && ThreadRun.isRead(s.typ[e])
        && orderBase.eventOf[s.key[e]] >= 0) {
      for (int i = 0; i < s.orderLen - 1; i++) {
        int a = s.order[i];
        if (ThreadRun.isWrite(s.typ[a]) && s.loc[a] == s.loc[e] && orderBase.eventOf[s.key[a]] >= 0
            && !orderBase.isSw(s.key[a], s.key[e])) {
          s.dead = true;
        }
      }
    }
    s.scheduled |= 1L << s.key[e];
    s.cont[t] = after;
  }

  /** Checks the pins of a complete run and records the execution. */
  private void finish(State s) {
    runs++;
    int n = s.n;
    int[] eventOf = new int[64];
    Arrays.fill(eventOf, -1);
    int pinnedEvents = 0;
    for (int e = 0; e < n; e++) {
      eventOf[s.key[e]] = e;
      if (s.pinned[e]) {
        pinnedEvents++;
      }
    }
    if (s.dead || pinnedEvents != pins.size() + s.chosenCount
        || base != null && s.chosenCount == 0) {
      return;
    }
    for (int r = 1; r < n; r++) {
      if (!s.pinned[r]) {
        continue;
      }
      Pin pin = s.chosen[r] >= 0 ? new Pin(s.chosen[r], s.rd[r]) : pins.get(s.key[r]);
      int w = pin.source() < 0 || pin.source() > 63 ? -1 : eventOf[pin.source()];
      if (w <= 0 || w == r || !ThreadRun.isWrite(s.typ[w]) || s.loc[w] != s.loc[r]
          || s.wr[w] != pin.value() || (s.pred[w] & (1L << r)) != 0
          || (s.pred[r] & (1L << w)) != 0) {
        return;
      }
      s.rf[r] = w;
    }
    long[] hb = new long[n];
    long[] so = new long[n];
    long[] sw = Arrays.copyOf(s.te, n);
    for (int y = 0; y < n; y++) {
      for (long m = s.pred[y]; m != 0; m &= m - 1) {
        hb[Long.numberOfTrailingZeros(m)] |= 1L << y;
      }
    }
    for (int i = 0; i < s.orderLen; i++) {
      int a = s.order[i];
      for (int j = i + 1; j < s.orderLen; j++) {
        int b = s.order[j];
        so[a] |= 1L << b;
        if (ThreadRun.isWrite(s.typ[a]) && ThreadRun.isRead(s.typ[b]) && s.loc[a] == s.loc[b]) {
          sw[a] |= 1L << b;
        }
      }
    }
    // An unlock event synchronizes with every later lock event of its monitor: in its thread
    // by the program order, in another thread by the order of the two outermost blocks.
    int[] at = new int[64];
    for (int i = 0; i < s.orderLen; i++) {
      at[s.order[i]] = i;
    }
    for (int u = 1; u < s.n; u++) {
      for (int b = 1; b < s.n && s.typ[u] == ThreadRun.UNLOCK; b++) {
        if (s.typ[b] == ThreadRun.LOCK && s.loc[b] == s.loc[u]
            && (s.tid[b] == s.tid[u] ? u < b : at[s.outerOf[u]] < at[s.outerOf[b]])) {
          sw[u] |= 1L << b;
        }
      }
    }
    ThreadRun[] rs = new ThreadRun[threads];
    for (int t = 0; t < threads; t++) {
      List<int[]> events = new ArrayList<>();
      for (int e = 1; e < n; e++) {
        if (s.tid[e] == t) {
          events.add(new int[] {s.typ[e], s.loc[e], s.rd[e], s.wr[e]});
        }
      }
      rs[t] = ThreadRun.of(events, s.env.get(t));
    }
    out.add(new Exec(rs, Arrays.copyOf(s.key, n), Arrays.copyOf(s.tid, n),
        Arrays.copyOf(s.typ, n), Arrays.copyOf(s.rf, n), Arrays.copyOf(s.rd, n),
        Arrays.copyOf(s.wr, n), hb, so, sw));
  }

  /** The pins of an execution: its unjustified reads with their sources and values. */
  static Map<Integer, Pin> pinsOf(Exec e) {
    Map<Integer, Pin> pins = new TreeMap<>();
    for (long m = e.unjustified; m != 0; m &= m - 1) {
      int r = Long.numberOfTrailingZeros(m);
      int ev = e.eventOf[r];
      pins.put(r, new Pin(e.source[ev], e.valueRead[ev]));
    }
    return pins;
  }

  /** A description of an execution that identifies it among the executions of a program. */
  static String signature(Exec e) {
    StringBuilder sb = new StringBuilder();
    for (long m = e.actions; m != 0; m &= m - 1) {
      int k = Long.numberOfTrailingZeros(m);
      int ev = e.eventOf[k];
      long bit = 1L << k;
      sb.append(k).append(':').append(e.source[ev]).append(':')
          .append(k != 0 && (e.writes & bit) != 0 ? e.value[ev] : 0).append(':')
          .append((e.reads & bit) != 0 ? e.valueRead[ev] : 0).append(':')
          .append(e.so[ev]).append(':').append(e.hb[ev]).append(' ');
    }
    return sb.toString();
  }

  /**
   * Entry point: {@code <programs> <first seed> [max accesses] [mode]}, with the modes of
   * {@link RandomPrograms#generate(long, int, String)}. For every program
   * and every set of pins of one of its executions, compares the generated executions with the
   * executions of the reference enumeration that have these pins.
   */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    String mode = args.length > 3 ? args[3] : null;
    long done = 0;
    long skipped = 0;
    long executions = 0;
    long pinSets = 0;
    long generated = 0;
    long missing = 0;
    long extra = 0;
    long twice = 0;
    long[] runs = new long[1];
    List<String> examples = new ArrayList<>();
    for (long seed = first; seed < first + programs; seed++) {
      Program program = RandomPrograms.generate(seed, maxAccesses, mode);
      Map<String, Integer> keys = new HashMap<>();
      List<Exec> all;
      try {
        all = Executions.enumerate(program, 4, keys);
      } catch (IllegalArgumentException ex) {
        skipped++;
        continue;
      }
      done++;
      executions += all.size();
      Map<Map<Integer, Pin>, Set<String>> expected = new HashMap<>();
      expected.put(new TreeMap<>(), new HashSet<>());
      for (Exec e : all) {
        expected.computeIfAbsent(pinsOf(e), p -> new HashSet<>()).add(signature(e));
      }
      for (Map.Entry<Map<Integer, Pin>, Set<String>> entry : expected.entrySet()) {
        pinSets++;
        Set<String> got = new HashSet<>();
        for (Exec e : generate(program, 4, keys, entry.getKey(), runs)) {
          generated++;
          if (!got.add(signature(e))) {
            twice++;
          }
        }
        long before = missing + extra;
        for (String sig : entry.getValue()) {
          if (!got.contains(sig)) {
            missing++;
          }
        }
        for (String sig : got) {
          if (!entry.getValue().contains(sig)) {
            extra++;
          }
        }
        if (missing + extra > before && examples.size() < 10) {
          examples.add("seed " + seed + " pins " + entry.getKey());
        }
      }
    }
    System.out.println("programs: " + done + " (skipped: " + skipped + ")");
    System.out.println("executions of the reference: " + executions);
    System.out.println("sets of pins: " + pinSets);
    System.out.println("generated executions: " + generated + " (complete runs: " + runs[0] + ")");
    System.out.println("  generated twice: " + twice);
    System.out.println("  of the reference, not generated: " + missing);
    System.out.println("  generated, not of the reference: " + extra);
    System.out.println("differences: " + examples);
  }
}
