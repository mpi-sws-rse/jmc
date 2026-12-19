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

  /**
   * Event type: a notification of one waiting thread; the location field holds the monitor. It
   * has no synchronizes-with edge.
   */
  public static final int NOTIFY = 10;

  /**
   * Event type: a notification of all waiting threads; the location field holds the monitor. It
   * has no synchronizes-with edge.
   */
  public static final int NOTIFY_ALL = 11;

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

  /** Whether the event is an unlock or lock event emitted by a {@link Stmt.Wait}. */
  final boolean[] wait;

  final Map<String, Integer> regs;

  /** The run is finished. */
  static final int FINISHED = 0;

  /** The run ends before a block of the monitor {@link #stopAt}. */
  static final int AT_LOCK = 1;

  /** The run ends before a join of the thread {@link #stopAt}. */
  static final int AT_JOIN = 2;

  /**
   * The run ends inside a wait on the monitor {@link #stopAt}, after its unlock events and
   * before its lock events.
   */
  static final int AT_WAIT = 3;

  /** How the run ends: {@link #FINISHED}, {@link #AT_LOCK}, {@link #AT_JOIN} or {@link #AT_WAIT}. */
  final int stop;

  /** The monitor or thread of the command the run ends before, if it is not finished. */
  final int stopAt;

  private ThreadRun(List<int[]> events, Map<String, Integer> regs) {
    this(events, regs, FINISHED, -1);
  }

  private ThreadRun(List<int[]> events, Map<String, Integer> regs, int stop, int stopAt) {
    this.stop = stop;
    this.stopAt = stopAt;
    int n = events.size();
    typ = new int[n];
    loc = new int[n];
    rd = new int[n];
    wr = new int[n];
    wait = new boolean[n];
    for (int i = 0; i < n; i++) {
      int[] e = events.get(i);
      typ[i] = e[0];
      loc[i] = e[1];
      rd[i] = e[2];
      wr[i] = e[3];
      wait[i] = e.length > 4 && e[4] != 0;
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
    return enumerate(body, answers, omega, started, false);
  }

  /**
   * As {@link #enumerate(List, int[][], int, boolean)}. With {@code blocked} the runs that end
   * before a block of a monitor the thread is not inside, before a join, or inside a wait, are
   * enumerated too (see {@link #stop}); whether the thread cannot go on there is decided when the runs of the
   * threads are combined.
   */
  static List<ThreadRun> enumerate(
      List<Stmt> body, int[][] answers, int omega, boolean started, boolean blocked) {
    List<ThreadRun> out = new ArrayList<>();
    List<int[]> events = new ArrayList<>();
    if (started) {
      events.add(new int[] {B, -1, 0, 0});
    }
    step(new Cont(body, 0, null), new HashMap<>(), events, answers, omega, started, blocked, out);
    return out;
  }

  private record Cont(List<Stmt> body, int idx, Cont next) {}

  /** The number of blocks of a monitor a thread is inside after the given events. */
  private static int depth(List<int[]> events, int monitor) {
    int depth = 0;
    for (int[] e : events) {
      if (e[1] == monitor) {
        depth += e[0] == LOCK ? 1 : e[0] == UNLOCK ? -1 : 0;
      }
    }
    return depth;
  }

  /** The monitors a thread is inside a block of at the end of this run, as a bit mask. */
  long held() {
    long held = 0;
    int[] depth = new int[64];
    for (int i = 0; i < typ.length; i++) {
      if (typ[i] == LOCK) {
        depth[loc[i]]++;
      } else if (typ[i] == UNLOCK) {
        depth[loc[i]]--;
      }
    }
    for (int m = 0; m < 64; m++) {
      if (depth[m] > 0) {
        held |= 1L << m;
      }
    }
    return held;
  }

  private static void step(
      Cont cont,
      Map<String, Integer> env,
      List<int[]> events,
      int[][] answers,
      int omega,
      boolean started,
      boolean blocked,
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
        if (blocked) {
          out.add(new ThreadRun(events, new HashMap<>(env), AT_JOIN, j.thread()));
        }
        events.add(new int[] {J, j.thread(), 0, 0});
        c = rest;
      } else if (s instanceof Stmt.If f) {
        boolean taken = f.cond().eval(lookup, omega) != 0;
        c = new Cont(taken ? f.thenBranch() : f.elseBranch(), 0, rest);
      } else if (s instanceof Stmt.Sync y) {
        if (blocked && depth(events, y.monitor()) == 0) {
          out.add(new ThreadRun(events, new HashMap<>(env), AT_LOCK, y.monitor()));
        }
        events.add(new int[] {LOCK, y.monitor(), 0, 0});
        c = new Cont(y.body(), 0, new Cont(List.of(new Stmt.Unlock(y.monitor())), 0, rest));
      } else if (s instanceof Stmt.Try y) {
        // Both outcomes are enumerated; whether an outcome is possible is decided when the runs
        // of the threads are combined. A thread inside a block of the monitor cannot fail.
        int depth = depth(events, y.monitor());
        List<int[]> locked = new ArrayList<>(events);
        locked.add(new int[] {LOCK, y.monitor(), 0, 0});
        Cont body = new Cont(y.body(), 0, new Cont(List.of(new Stmt.Unlock(y.monitor())), 0, rest));
        step(body, new HashMap<>(env), locked, answers, omega, started, blocked, out);
        if (depth == 0) {
          List<int[]> failed = new ArrayList<>(events);
          failed.add(new int[] {FAIL, y.monitor(), 0, 0});
          step(new Cont(y.otherwise(), 0, rest), new HashMap<>(env), failed, answers, omega, started, blocked, out);
        }
        return;
      } else if (s instanceof Stmt.Unlock y) {
        events.add(new int[] {UNLOCK, y.monitor(), 0, 0});
        c = rest;
      } else if (s instanceof Stmt.Wait y) {
        int depth = depth(events, y.monitor());
        if (depth == 0) {
          throw new IllegalArgumentException("wait outside a block of monitor " + y.monitor());
        }
        for (int i = 0; i < depth; i++) {
          events.add(new int[] {UNLOCK, y.monitor(), 0, 0, 1});
        }
        if (blocked) {
          out.add(new ThreadRun(events, new HashMap<>(env), AT_WAIT, y.monitor()));
        }
        for (int i = 0; i < depth; i++) {
          events.add(new int[] {LOCK, y.monitor(), 0, 0, 1});
        }
        c = rest;
      } else if (s instanceof Stmt.Notify || s instanceof Stmt.NotifyAll) {
        boolean one = s instanceof Stmt.Notify;
        int monitor = one ? ((Stmt.Notify) s).monitor() : ((Stmt.NotifyAll) s).monitor();
        if (depth(events, monitor) == 0) {
          throw new IllegalArgumentException("notification outside a block of monitor " + monitor);
        }
        events.add(new int[] {one ? NOTIFY : NOTIFY_ALL, monitor, 0, 0});
        c = rest;
      } else if (s instanceof Stmt.Load l) {
        for (int v : answers[l.loc()]) {
          Map<String, Integer> env2 = new HashMap<>(env);
          List<int[]> events2 = new ArrayList<>(events);
          env2.put(l.reg(), v);
          events2.add(new int[] {R, l.loc(), v, 0});
          step(rest, env2, events2, answers, omega, started, blocked, out);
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
          step(rest, env2, events2, answers, omega, started, blocked, out);
        }
        return;
      } else {
        throw new IllegalStateException("statement " + s);
      }
    }
  }
}
