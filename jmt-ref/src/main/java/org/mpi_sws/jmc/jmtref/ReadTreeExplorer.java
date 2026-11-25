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
 *
 * <p>Each pinned read carries an <em>obligation</em>: its default source at the time it was
 * pinned, with the value that source had. A run is accepted only if every obligation still
 * occurs with its value. Without obligations the explorer reports executions that are not valid
 * (see {@link #changedDefaultSource}). The state of the explorer is the run with its
 * obligations; one execution may be reached with several sets of obligations.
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

    /** For each pinned read, its default source when it was pinned, with the value it had. */
    final TreeMap<String, Pin> obligations;

    Run(TreeMap<String, Pin> pins, TreeMap<String, Pin> obligations) {
      this.pins = pins;
      this.obligations = obligations;
    }

    /** The execution with its obligations: identifies the state of the explorer. */
    String state() {
      return signature() + "| " + obligations;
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

  /** The states met. With {@code exhaustive} every state is explored once, without parents. */
  final Set<String> states = new HashSet<>();
  boolean exhaustive;

  ReadTreeExplorer(Program program, int omega) {
    this.program = program;
    this.omega = omega;
  }

  /** Runs the program under {@code pins}; null if the run is not accepted. */
  Run run(TreeMap<String, Pin> pins, TreeMap<String, Pin> obligations) {
    Run out = new Run(pins, obligations);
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
    if (WITH_OBLIGATIONS) {
      for (Map.Entry<String, Pin> o : obligations.entrySet()) {
        Event r = out.byKey.get(o.getKey());
        String u = o.getValue().write();
        if (u.equals("init")) {
          continue;
        }
        Event w = out.byKey.get(u);
        if (w == null || w.isRead || w.loc != r.loc || w.tid != r.tid || w.index > r.index
            || w.value != o.getValue().value()) {
          return null;
        }
      }
    }
    return out;
  }

  private static final boolean WITH_OBLIGATIONS =
      !Boolean.getBoolean("jmtref.noObligations");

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
    for (Pin o : t.obligations.values()) {
      pinned.add(o.write());
    }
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

  /** The greatest number of reads pinned in one step. */
  private static final int BATCH = Integer.getInteger("jmtref.batch", 1);

  /** The subsets of {@code keys} with 1 to {@code BATCH} elements: smaller first, then greater keys first. */
  private static List<List<String>> batches(List<String> keys) {
    List<List<String>> out = new ArrayList<>();
    for (int size = 1; size <= BATCH && size <= keys.size(); size++) {
      choose(keys, size, 0, new ArrayList<>(), out);
    }
    return out;
  }

  private static void choose(
      List<String> keys, int size, int from, List<String> chosen, List<List<String>> out) {
    if (chosen.size() == size) {
      out.add(new ArrayList<>(chosen));
      return;
    }
    for (int i = from; i < keys.size(); i++) {
      chosen.add(keys.get(i));
      choose(keys, size, i + 1, chosen, out);
      chosen.remove(chosen.size() - 1);
    }
  }

  /**
   * The parent of a run with at least one pin, or null: the run without the first batch of pinned
   * reads, in the order of {@link #batches} on the pinned reads from the greatest key down, for
   * which the run is accepted, every read of the batch has its obligation as default source, the
   * local step holds, and the run without the batch is reachable.
   */
  Run parent(Run t) {
    for (List<String> batch : batches(new ArrayList<>(t.pins.descendingKeySet()))) {
      TreeMap<String, Pin> fewer = new TreeMap<>(t.pins);
      TreeMap<String, Pin> fewerObligations = new TreeMap<>(t.obligations);
      for (String r : batch) {
        fewer.remove(r);
        fewerObligations.remove(r);
      }
      Run s = run(fewer, fewerObligations);
      if (s == null) {
        continue;
      }
      boolean ok = true;
      for (String r : batch) {
        ok = ok
            && isLocalStep(s, t, r)
            && s.byKey.get(r).source.equals(t.obligations.get(r).write())
            && s.byKey.get(r).value == t.obligations.get(r).value();
      }
      if (ok && (!EXACT || isReachable(s))) {
        return s;
      }
    }
    return null;
  }

  /** Whether the parent must be reachable; otherwise any accepted predecessor is taken. */
  private static final boolean EXACT = !Boolean.getBoolean("jmtref.cheapParent");

  /** Number of reachability decisions that were not answered from the table. */
  long decisions;

  private final Map<String, Boolean> reachable = new HashMap<>();

  /**
   * Whether a state is reachable: it has no pin, or it has a parent. The decision ranges over
   * the subsets of the pinned reads of the state; its obligations are fixed.
   */
  boolean isReachable(Run s) {
    if (s.pins.isEmpty()) {
      return true;
    }
    Boolean known = reachable.get(s.state());
    if (known == null) {
      decisions++;
      known = parent(s) != null;
      reachable.put(s.state(), known);
    }
    return known;
  }

  /**
   * Whether no reachable state has the execution of {@code t} with obligations that are smaller
   * in the order of their printed form. An execution is reported at its canonical state only.
   * The candidates give each pinned read init or a write of its thread before it.
   */
  boolean isCanonical(Run t) {
    List<String> reads = new ArrayList<>(t.pins.keySet());
    return !hasSmaller(t, reads, 0, new TreeMap<>());
  }

  private boolean hasSmaller(Run t, List<String> reads, int i, TreeMap<String, Pin> chosen) {
    if (i == reads.size()) {
      if (chosen.toString().compareTo(t.obligations.toString()) >= 0) {
        return false;
      }
      Run other = run(new TreeMap<>(t.pins), new TreeMap<>(chosen));
      return other != null && isReachable(other);
    }
    Event r = t.byKey.get(reads.get(i));
    chosen.put(r.key, new Pin("init", Expr.norm(program.initial()[r.loc], omega)));
    if (hasSmaller(t, reads, i + 1, chosen)) {
      return true;
    }
    for (Event w : t.events) {
      if (!w.isRead && w.loc == r.loc && w.tid == r.tid && w.index < r.index) {
        chosen.put(r.key, new Pin(w.key, w.value));
        if (hasSmaller(t, reads, i + 1, chosen)) {
          return true;
        }
      }
    }
    chosen.remove(r.key);
    return false;
  }

  void explore(Run s) {
    if (exhaustive || isCanonical(s)) {
      visited.add(s.signature());
    }
    states.add(s.state());
    List<String> reads = new ArrayList<>();
    for (Event r : s.events) {
      if (r.isRead && !s.pins.containsKey(r.key)) {
        reads.add(r.key);
      }
    }
    for (List<String> batch : batches(reads)) {
      extend(s, batch, 0, new TreeMap<>(s.pins));
    }
  }

  /** Tries every choice of new sources for the reads of {@code batch} from position {@code i}. */
  private void extend(Run s, List<String> batch, int i, TreeMap<String, Pin> more) {
    if (i < batch.size()) {
      Event r = s.byKey.get(batch.get(i));
      for (Event w : s.events) {
        if (!w.isRead && w.loc == r.loc && w.tid != r.tid) {
          more.put(r.key, new Pin(w.key, w.value));
          extend(s, batch, i + 1, more);
          more.remove(r.key);
        }
      }
      return;
    }
    attempts++;
    TreeMap<String, Pin> pins = new TreeMap<>(more);
    TreeMap<String, Pin> obligations = new TreeMap<>(s.obligations);
    for (String key : batch) {
      Event r = s.byKey.get(key);
      obligations.put(key, new Pin(r.source, r.value));
    }
    Run t = run(pins, obligations);
    if (t == null) {
      rejectedRuns++;
      return;
    }
    for (String key : batch) {
      if (!isLocalStep(s, t, key)) {
        rejectedSteps++;
        return;
      }
    }
    if (exhaustive) {
      if (states.add(t.state())) {
        explore(t);
      }
      return;
    }
    Run p = parent(t);
    if (p == null || !p.state().equals(s.state())) {
      otherParent++;
      return;
    }
    explore(t);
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

  /**
   * A program on which a later pin changes the value of the default source of an earlier pinned
   * read: {@code r = x; z = r; q = z; y = q || z = 5 || s = y; x = s}.
   */
  static Program changedDefaultSource() {
    // Locations: z = 0, y = 1, x = 2. The thread with r and q is the last one, so that the key
    // of r is the greatest pinned key.
    List<Stmt> first =
        List.of(
            new Stmt.Load("r", 2),
            new Stmt.Store(0, Expr.reg("r")),
            new Stmt.Load("q", 0),
            new Stmt.Store(1, Expr.reg("q")));
    List<Stmt> second = List.of(new Stmt.Store(0, Expr.konst(5)));
    List<Stmt> third = List.of(new Stmt.Load("s", 1), new Stmt.Store(2, Expr.reg("s")));
    return new Program(
        "changed-default-source",
        List.of(second, third, first),
        List.of("z", "y", "x"),
        new boolean[3],
        new int[3],
        null,
        false);
  }

  /**
   * A program with a valid execution in which two reads must receive their final sources in the
   * same stage: {@code r1 = x; r2 = y; z = (r1 == r2) || s = z; x = s; y = s}, all reads 1.
   */
  static Program simultaneousReads() {
    List<Stmt> first =
        List.of(
            new Stmt.Load("r1", 0),
            new Stmt.Load("r2", 1),
            new Stmt.Store(2, Expr.bin(Expr.Op.EQ, Expr.reg("r1"), Expr.reg("r2"))));
    List<Stmt> second =
        List.of(
            new Stmt.Load("s", 2),
            new Stmt.Store(0, Expr.reg("s")),
            new Stmt.Store(1, Expr.reg("s")));
    return new Program(
        "simultaneous-reads",
        List.of(first, second),
        List.of("x", "y", "z"),
        new boolean[3],
        new int[3],
        null,
        false);
  }

  private static void example(Program program) {
    List<Exec> all = Executions.enumerate(program, 4);
    StageSearch search = new StageSearch(all, 5_000_000);
    System.out.println("reference search complete: " + search.run());
    Set<String> validSet = new HashSet<>();
    for (StageSearch.State s : search.reachable()) {
      validSet.add(signature(all.get(s.exec())));
    }
    ReadTreeExplorer explorer = new ReadTreeExplorer(program, 4);
    explorer.explore(explorer.run(new TreeMap<>(), new TreeMap<>()));
    Set<String> seen = new HashSet<>(explorer.visited);
    ReadTreeExplorer all2 = new ReadTreeExplorer(program, 4);
    all2.exhaustive = true;
    all2.explore(all2.run(new TreeMap<>(), new TreeMap<>()));
    System.out.println("executions: " + all.size() + ", valid: " + validSet.size()
        + ", visited: " + explorer.visited.size() + ", distinct: " + seen.size()
        + ", states by parent rule: " + explorer.states.size()
        + ", states reachable: " + all2.states.size());
    for (String v : seen) {
      if (!validSet.contains(v)) {
        System.out.println("visited, not valid: " + v);
      }
    }
    for (String v : validSet) {
      if (!seen.contains(v)) {
        System.out.println("valid, not visited: " + v);
      }
    }
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states]}, or example. */
  public static void main(String[] args) {
    if (args[0].equals("litmus")) {
      // One line per litmus file: the explorer against the reference search.
      for (int i = 1; i < args.length; i++) {
        String name = args[i].substring(args[i].lastIndexOf('/') + 1);
        try {
          Program program =
              Litmus.parse(java.nio.file.Files.readString(java.nio.file.Path.of(args[i])));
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
            System.out.println(name + ": skipped, synchronization actions");
            continue;
          }
          StageSearch search = new StageSearch(all, 5_000_000);
          if (!search.run()) {
            System.out.println(name + ": skipped, reference search incomplete");
            continue;
          }
          Set<String> validSet = new HashSet<>();
          for (StageSearch.State st : search.reachable()) {
            validSet.add(signature(all.get(st.exec())));
          }
          ReadTreeExplorer explorer = new ReadTreeExplorer(program, 4);
          explorer.explore(explorer.run(new TreeMap<>(), new TreeMap<>()));
          Set<String> seen = new HashSet<>(explorer.visited);
          long miss = validSet.stream().filter(v -> !seen.contains(v)).count();
          long extra = seen.stream().filter(v -> !validSet.contains(v)).count();
          System.out.println(name + ": executions " + all.size() + ", valid " + validSet.size()
              + ", visited " + explorer.visited.size() + ", twice "
              + (explorer.visited.size() - seen.size()) + ", missing " + miss + ", not valid "
              + extra + ", candidates " + explorer.attempts + ", decisions "
              + explorer.decisions + (miss + extra > 0 ? "  DIFFERENT" : ""));
        } catch (RuntimeException | java.io.IOException ex) {
          System.out.println(name + ": skipped, " + ex);
        }
      }
      return;
    }
    if (args[0].equals("example")) {
      example(args.length > 1 && args[1].equals("simultaneous")
          ? simultaneousReads() : changedDefaultSource());
      return;
    }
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
    long decisions = 0;
    long reachableStates = 0;
    long parentStates = 0;
    long reachableExecutions = 0;
    long reachableNotValid = 0;
    long statesMissed = 0;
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
        explorer.explore(explorer.run(new TreeMap<>(), new TreeMap<>()));
      } catch (IllegalStateException unsupported) {
        // A compare-and-exchange; the explorer handles loads and stores only.
        complete--;
        skipped++;
        continue;
      }
      Set<String> seen = new HashSet<>(explorer.visited);
      ReadTreeExplorer every = new ReadTreeExplorer(program, 4);
      every.exhaustive = true;
      every.explore(every.run(new TreeMap<>(), new TreeMap<>()));
      reachableStates += every.states.size();
      parentStates += explorer.states.size();
      Set<String> everyExecution = new HashSet<>(every.visited);
      reachableExecutions += everyExecution.size();
      for (String v : everyExecution) {
        if (!validSet.contains(v)) {
          reachableNotValid++;
        }
      }
      for (String v : every.states) {
        if (!explorer.states.contains(v)) {
          statesMissed++;
        }
      }
      valid += validSet.size();
      visited += explorer.visited.size();
      duplicates += explorer.visited.size() - seen.size();
      attempts += explorer.attempts;
      rejectedRuns += explorer.rejectedRuns;
      rejectedSteps += explorer.rejectedSteps;
      otherParent += explorer.otherParent;
      decisions += explorer.decisions;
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
    System.out.println("  states reachable (no parent rule): " + reachableStates
        + ", their executions: " + reachableExecutions + ", not valid: " + reachableNotValid);
    System.out.println("  states visited with the parent rule: " + parentStates
        + ", reachable states not visited: " + statesMissed);
    System.out.println("  candidate pins tried: " + attempts);
    System.out.println("    run not accepted: " + rejectedRuns);
    System.out.println("    no local step: " + rejectedSteps);
    System.out.println("    another parent: " + otherParent);
    System.out.println("  reachability decisions: " + decisions);
    System.out.println("programs with a difference: " + programsWithDifference + " " + examples);
  }
}
