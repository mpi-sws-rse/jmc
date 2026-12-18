package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One complete run of one thread: the events it emits, in order, for one sequence of
 * values received at its reads, and its final registers.
 */
public final class ThreadRun {

  /** Event type: a read, including a failed compare-and-exchange. */
  public static final int R = 0;

  /** Event type: a write. */
  public static final int W = 1;

  /** Event type: an update (successful compare-and-exchange), both a read and a write. */
  public static final int U = 2;

  /** Event type: the start of another thread; the location field holds that thread. */
  public static final int S = 3;

  /** Event type: the join of another thread; the location field holds that thread. */
  public static final int J = 4;

  /** Event type: the first action of a thread that is started by another thread. */
  public static final int B = 5;

  /** Event type: the last action of a thread that is started by another thread. */
  public static final int E = 6;

  /** Event type: the lock of a monitor; the location field holds the monitor. */
  public static final int LOCK = 7;

  /** Event type: the unlock of a monitor; the location field holds the monitor. */
  public static final int UNLOCK = 8;

  /**
   * Event type: a failed lock attempt; the location field holds the monitor. It has no
   * synchronizes-with edge.
   */
  public static final int FAIL = 9;

  /** Whether an event of this type reads a location. */
  static boolean isRead(int typ) {
    return typ == R || typ == U;
  }

  /** Whether an event of this type writes a location. */
  static boolean isWrite(int typ) {
    return typ == W || typ == U;
  }

  /** Whether an event of this type accesses a location. */
  static boolean isAccess(int typ) {
    return typ <= U;
  }

  final int[] typ;
  final int[] loc;
  final int[] rd;
  final int[] wr;
  final Map<String, Integer> regs;

  private ThreadRun(List<int[]> events, Map<String, Integer> regs) {
    int n = events.size();
    typ = new int[n];
    loc = new int[n];
    rd = new int[n];
    wr = new int[n];
    for (int i = 0; i < n; i++) {
      int[] e = events.get(i);
      typ[i] = e[0];
      loc[i] = e[1];
      rd[i] = e[2];
      wr[i] = e[3];
    }
    this.regs = regs;
  }

  /** A run given by its events, each {@code {type, location, value read, value written}}. */
  static ThreadRun of(List<int[]> events, Map<String, Integer> regs) {
    return new ThreadRun(events, regs);
  }

  int size() {
    return typ.length;
  }

  /**
   * Enumerates all runs of a thread in which every read of location {@code x} receives a value
   * from {@code answers[x]}.
   */
  static List<ThreadRun> enumerate(List<Stmt> body, int[][] answers, int omega) {
    return enumerate(body, answers, omega, false);
  }

  /**
   * As {@link #enumerate(List, int[][], int)}. With {@code started} the thread is started by
   * another thread: its runs begin with a first-action event and end with a last-action event.
   *
   * @throws IllegalArgumentException if a run starts a thread twice or joins a thread it has
   *     not started
   */
  static List<ThreadRun> enumerate(List<Stmt> body, int[][] answers, int omega, boolean started) {
    List<ThreadRun> out = new ArrayList<>();
    List<int[]> events = new ArrayList<>();
    if (started) {
      events.add(new int[] {B, -1, 0, 0});
    }
    step(new Cont(body, 0, null), new HashMap<>(), events, answers, omega, started, out);
    return out;
  }

  private record Cont(List<Stmt> body, int idx, Cont next) {}

  private static void step(
      Cont cont,
      Map<String, Integer> env,
      List<int[]> events,
      int[][] answers,
      int omega,
      boolean started,
      List<ThreadRun> out) {
    Cont c = cont;
    Expr.Env lookup = (tid, reg) -> env.getOrDefault(reg, 0);
    while (true) {
      if (c == null) {
        if (started) {
          events.add(new int[] {E, -1, 0, 0});
        }
        out.add(new ThreadRun(events, env));
        return;
      }
      if (c.idx == c.body.size()) {
        c = c.next;
        continue;
      }
      Stmt s = c.body.get(c.idx);
      Cont rest = new Cont(c.body, c.idx + 1, c.next);
      if (s instanceof Stmt.Assign a) {
        env.put(a.reg(), a.expr().eval(lookup, omega));
        c = rest;
      } else if (s instanceof Stmt.Store st) {
        events.add(new int[] {W, st.loc(), 0, st.expr().eval(lookup, omega)});
        c = rest;
      } else if (s instanceof Stmt.Start st) {
        for (int[] e : events) {
          if (e[0] == S && e[1] == st.thread()) {
            throw new IllegalArgumentException("thread " + st.thread() + " is started twice");
          }
        }
        events.add(new int[] {S, st.thread(), 0, 0});
        c = rest;
      } else if (s instanceof Stmt.Join j) {
        boolean seen = false;
        for (int[] e : events) {
          seen |= e[0] == S && e[1] == j.thread();
        }
        if (!seen) {
          throw new IllegalArgumentException("thread " + j.thread() + " is joined, not started");
        }
        events.add(new int[] {J, j.thread(), 0, 0});
        c = rest;
      } else if (s instanceof Stmt.If f) {
        boolean taken = f.cond().eval(lookup, omega) != 0;
        c = new Cont(taken ? f.thenBranch() : f.elseBranch(), 0, rest);
      } else if (s instanceof Stmt.Sync y) {
        events.add(new int[] {LOCK, y.monitor(), 0, 0});
        c = new Cont(y.body(), 0, new Cont(List.of(new Stmt.Unlock(y.monitor())), 0, rest));
      } else if (s instanceof Stmt.Try y) {
        // Both outcomes are enumerated; whether an outcome is possible is decided when the runs
        // of the threads are combined. A thread inside a block of the monitor cannot fail.
        int depth = 0;
        for (int[] e : events) {
          if (e[1] == y.monitor()) {
            depth += e[0] == LOCK ? 1 : e[0] == UNLOCK ? -1 : 0;
          }
        }
        List<int[]> locked = new ArrayList<>(events);
        locked.add(new int[] {LOCK, y.monitor(), 0, 0});
        Cont body = new Cont(y.body(), 0, new Cont(List.of(new Stmt.Unlock(y.monitor())), 0, rest));
        step(body, new HashMap<>(env), locked, answers, omega, started, out);
        if (depth == 0) {
          List<int[]> failed = new ArrayList<>(events);
          failed.add(new int[] {FAIL, y.monitor(), 0, 0});
          step(new Cont(y.otherwise(), 0, rest), new HashMap<>(env), failed, answers, omega, started, out);
        }
        return;
      } else if (s instanceof Stmt.Unlock y) {
        events.add(new int[] {UNLOCK, y.monitor(), 0, 0});
        c = rest;
      } else if (s instanceof Stmt.Load l) {
        for (int v : answers[l.loc()]) {
          Map<String, Integer> env2 = new HashMap<>(env);
          List<int[]> events2 = new ArrayList<>(events);
          env2.put(l.reg(), v);
          events2.add(new int[] {R, l.loc(), v, 0});
          step(rest, env2, events2, answers, omega, started, out);
        }
        return;
      } else if (s instanceof Stmt.Cax x) {
        int expected = x.expected().eval(lookup, omega);
        int update = x.update().eval(lookup, omega);
        for (int v : answers[x.loc()]) {
          Map<String, Integer> env2 = new HashMap<>(env);
          List<int[]> events2 = new ArrayList<>(events);
          env2.put(x.reg(), v);
          if (v == expected) {
            events2.add(new int[] {U, x.loc(), v, update});
          } else {
            events2.add(new int[] {R, x.loc(), v, 0});
          }
          step(rest, env2, events2, answers, omega, started, out);
        }
        return;
      } else {
        throw new IllegalStateException("statement " + s);
      }
    }
  }
}
