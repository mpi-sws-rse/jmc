package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * A stateless explorer of the valid executions of a program without synchronization actions,
 * and its comparison with the reference search.
 *
 * <p>The explorer never enumerates executions. It runs the program under a <em>pin set</em>: a
 * map from keys of reads to a write and a value. A pinned read receives its pinned value; every
 * other read receives the value of its <em>default</em> source, the last write of its own thread
 * to the location, or the initial value. A run is accepted if every pinned read occurs, its
 * pinned write occurs with the pinned value, and the write is not the default source and not in
 * the thread of the read.
 *
 * <p>The explorer starts from the run with no pins. From an accepted run it tries every read
 * that is not pinned and every other write of its location as a new pin. The new run is a child
 * if the <em>local step</em> holds (the new read, its new source and its old default source
 * occur in both runs with the same values, and the pinned keys of a thread keep their order) and
 * the <em>parent</em> of the new run is the current run. The parent of a run removes the
 * greatest pinned read for which the run without that pin is accepted and the local step holds.
 */
public final class ReadTreeExplorer {

  /** One memory event of a run. */
  record Event(int tid, int index, boolean isRead, int loc, int value, String key, String source) {}

  /** A pin: the key of the write a read reads from, and the value it receives. */
  record Pin(String write, int value) {}

  /** A run of the program under a pin set. */
  static final class Run {
    final List<Event> events = new ArrayList<>();
    final Map<String, Event> byKey = new HashMap<>();
    final TreeMap<String, Pin> pins;

    Run(TreeMap<String, Pin> pins) {
      this.pins = pins;
    }

    /** The reads with their sources, the writes with their values: identifies the execution. */
    String signature() {
      StringBuilder sb = new StringBuilder();
      for (Event e : events) {
        sb.append(e.key).append(e.isRead ? "<" + e.source : "=" + e.value).append(' ');
      }
      return sb.toString();
    }
  }

  private final Program program;
  private final int omega;
  long attempts;
  long rejectedRuns;
  long rejectedSteps;
  long otherParent;
  final List<String> visited = new ArrayList<>();

  ReadTreeExplorer(Program program, int omega) {
    this.program = program;
    this.omega = omega;
  }

  /** Runs the program under {@code pins}; null if the run is not accepted. */
  Run run(TreeMap<String, Pin> pins) {
    Run out = new Run(pins);
    Set<String> used = new HashSet<>();
    for (int t = 0; t < program.threads().size(); t++) {
      Map<String, Integer> env = new HashMap<>();
      Map<String, Integer> rank = new HashMap<>();
      Map<Integer, Event> lastWrite = new HashMap<>();
      int[] index = {0};
      runBody(program.threads().get(t), t, env, rank, lastWrite, index, pins, used, out);
    }
    if (used.size() != pins.size()) {
      return null;
    }
    for (Map.Entry<String, Pin> p : pins.entrySet()) {
      Event r = out.byKey.get(p.getKey());
      Event w = out.byKey.get(p.getValue().write());
      if (w == null || w.isRead || w.loc != r.loc || w.value != p.getValue().value()
          || w.tid == r.tid) {
        return null;
      }
    }
    return out;
  }

  private void runBody(
      List<Stmt> body,
      int t,
      Map<String, Integer> env,
      Map<String, Integer> rank,
      Map<Integer, Event> lastWrite,
      int[] index,
      TreeMap<String, Pin> pins,
      Set<String> used,
      Run out) {
    Expr.Env lookup = (tid, reg) -> env.getOrDefault(reg, 0);
    for (Stmt s : body) {
      if (s instanceof Stmt.Assign a) {
        env.put(a.reg(), a.expr().eval(lookup, omega));
      } else if (s instanceof Stmt.Store st) {
        String similar = t + ":W:" + st.loc();
        String key = similar + ":" + (rank.merge(similar, 1, Integer::sum) - 1);
        Event e =
            new Event(t, index[0]++, false, st.loc(), st.expr().eval(lookup, omega), key, null);
        out.events.add(e);
        out.byKey.put(key, e);
        lastWrite.put(st.loc(), e);
      } else if (s instanceof Stmt.Load l) {
        String similar = t + ":R:" + l.loc();
        String key = similar + ":" + (rank.merge(similar, 1, Integer::sum) - 1);
        Event def = lastWrite.get(l.loc());
        String source = def == null ? "init" : def.key;
        int value = def == null ? Expr.norm(program.initial()[l.loc()], omega) : def.value;
        Pin pin = pins.get(key);
        if (pin != null) {
          used.add(key);
          // A pin on the default source is not a pin: the read would not be unjustified.
          if (pin.write().equals(source)) {
            used.remove(key);
          }
          source = pin.write();
          value = pin.value();
        }
        Event e = new Event(t, index[0]++, true, l.loc(), value, key, source);
        out.events.add(e);
        out.byKey.put(key, e);
        env.put(l.reg(), value);
      } else if (s instanceof Stmt.If f) {
        boolean taken = f.cond().eval(lookup, omega) != 0;
        runBody(taken ? f.thenBranch() : f.elseBranch(), t, env, rank, lastWrite, index, pins,
            used, out);
      } else {
        throw new IllegalStateException("statement " + s);
      }
    }
  }

  /** The default source of the read {@code r} in {@code x}: the key of a write, or init. */
  private static String defaultSource(Run x, Event r) {
    String source = "init";
    for (Event e : x.events) {
      if (e.tid == r.tid && e.index < r.index && !e.isRead && e.loc == r.loc) {
        source = e.key;
      }
    }
    return source;
  }

  private static boolean sameValue(Run s, Run t, String key) {
    if (key.equals("init")) {
      return true;
    }
    Event a = s.byKey.get(key);
    Event b = t.byKey.get(key);
    return a != null && b != null && !a.isRead && !b.isRead && a.value == b.value;
  }

  /** Whether the local step from {@code s} to {@code t} at the read with key {@code r} holds. */
  private static boolean isLocalStep(Run s, Run t, String r) {
    Event inS = s.byKey.get(r);
    Event inT = t.byKey.get(r);
    if (inS == null || inT == null || !inS.isRead || !inT.isRead) {
      return false;
    }
    String w = t.pins.get(r).write();
    String u = inS.source;
    if (!sameValue(s, t, w) || !sameValue(s, t, u)) {
      return false;
    }
    // The pinned keys of a thread keep their order.
    List<String> pinned = new ArrayList<>();
    pinned.add(u);
    for (Map.Entry<String, Pin> p : t.pins.entrySet()) {
      pinned.add(p.getKey());
      pinned.add(p.getValue().write());
    }
    for (String a : pinned) {
      for (String b : pinned) {
        Event as = s.byKey.get(a);
        Event bs = s.byKey.get(b);
        Event at = t.byKey.get(a);
        Event bt = t.byKey.get(b);
        if (as == null || bs == null || at == null || bt == null || as.tid != bs.tid) {
          continue;
        }
        if ((as.index < bs.index) != (at.index < bt.index)) {
          return false;
        }
      }
    }
    return true;
  }

  /** The parent of a run with at least one pin, or null. */
  Run parent(Run t) {
    for (String r : t.pins.descendingKeySet()) {
      TreeMap<String, Pin> fewer = new TreeMap<>(t.pins);
      fewer.remove(r);
      Run s = run(fewer);
      if (s != null && isLocalStep(s, t, r)) {
        return s;
      }
    }
    return null;
  }

  void explore(Run s) {
    visited.add(s.signature());
    for (Event r : s.events) {
      if (!r.isRead || s.pins.containsKey(r.key)) {
        continue;
      }
      List<Pin> options = new ArrayList<>();
      for (Event w : s.events) {
        if (!w.isRead && w.loc == r.loc && w.tid != r.tid) {
          options.add(new Pin(w.key, w.value));
        }
      }
      for (Pin pin : options) {
        attempts++;
        TreeMap<String, Pin> more = new TreeMap<>(s.pins);
        more.put(r.key, pin);
        Run t = run(more);
        if (t == null) {
          rejectedRuns++;
          continue;
        }
        if (!isLocalStep(s, t, r.key)) {
          rejectedSteps++;
          continue;
        }
        Run p = parent(t);
        if (p == null || !p.signature().equals(s.signature())) {
          otherParent++;
          continue;
        }
        explore(t);
      }
    }
  }

  /** The signature of an enumerated execution, in the format of {@link Run#signature}. */
  static String signature(Exec e) {
    String[] key = new String[e.size];
    key[0] = "init";
    Map<String, Integer> rank = new HashMap<>();
    int[] local = new int[e.runs.length];
    for (int x = 1; x < e.size; x++) {
      int t = e.tid[x];
      ThreadRun run = e.runs[t];
      int i = local[t]++;
      String similar = t + (run.typ[i] == ThreadRun.R ? ":R:" : ":W:") + run.loc[i];
      key[x] = similar + ":" + (rank.merge(similar, 1, Integer::sum) - 1);
    }
    StringBuilder sb = new StringBuilder();
    int[] eventOfKey = new int[64];
    for (int x = 0; x < e.size; x++) {
      eventOfKey[e.keyOf[x]] = x;
    }
    for (int x = 1; x < e.size; x++) {
      boolean isRead = e.source[x] >= 0;
      sb.append(key[x])
          .append(isRead ? "<" + key[eventOfKey[e.source[x]]] : "=" + e.value[x])
          .append(' ');
    }
    return sb.toString();
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states]}. */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    int complete = 0;
    int programsWithDifference = 0;
    int skipped = 0;
    long valid = 0;
    long visited = 0;
    long duplicates = 0;
    long missing = 0;
    long notValid = 0;
    long attempts = 0;
    long rejectedRuns = 0;
    long rejectedSteps = 0;
    long otherParent = 0;
    List<String> examples = new ArrayList<>();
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
      Set<String> validSet = new HashSet<>();
      for (StageSearch.State s : search.reachable()) {
        validSet.add(signature(all.get(s.exec())));
      }
      ReadTreeExplorer explorer = new ReadTreeExplorer(program, 4);
      try {
        explorer.explore(explorer.run(new TreeMap<>()));
      } catch (IllegalStateException unsupported) {
        // A compare-and-exchange; the explorer handles loads and stores only.
        complete--;
        skipped++;
        continue;
      }
      Set<String> seen = new HashSet<>(explorer.visited);
      valid += validSet.size();
      visited += explorer.visited.size();
      duplicates += explorer.visited.size() - seen.size();
      attempts += explorer.attempts;
      rejectedRuns += explorer.rejectedRuns;
      rejectedSteps += explorer.rejectedSteps;
      otherParent += explorer.otherParent;
      long miss = validSet.stream().filter(v -> !seen.contains(v)).count();
      long extra = seen.stream().filter(v -> !validSet.contains(v)).count();
      missing += miss;
      notValid += extra;
      if (miss + extra + explorer.visited.size() - seen.size() > 0) {
        programsWithDifference++;
        if (examples.size() < 10) {
          examples.add("seed " + seed + " (missing " + miss + ", not valid " + extra + ")");
        }
      }
    }
    System.out.println("programs without synchronization actions, search complete: " + complete);
    System.out.println("  skipped (compare-and-exchange): " + skipped);
    System.out.println("  valid executions (reference search): " + valid);
    System.out.println("  executions visited by the explorer: " + visited);
    System.out.println("  visited twice: " + duplicates);
    System.out.println("  valid, not visited: " + missing);
    System.out.println("  visited, not valid: " + notValid);
    System.out.println("  candidate pins tried: " + attempts);
    System.out.println("    run not accepted: " + rejectedRuns);
    System.out.println("    no local step: " + rejectedSteps);
    System.out.println("    another parent: " + otherParent);
    System.out.println("programs with a difference: " + programsWithDifference + " " + examples);
  }
}
