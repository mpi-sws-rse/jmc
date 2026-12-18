package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Generator of small random programs: two or three threads over two or three locations, each
 * plain or volatile, with loads, stores of constants and of expressions over the values read,
 * conditionals on the values read, and compare-and-exchange on volatile locations. A program has
 * at most {@code maxAccesses} memory-access statements, counting both branches of a conditional.
 */
public final class RandomPrograms {

  private final Random rnd;
  private final int maxAccesses;
  private int accesses;
  private int nextReg;
  private int numLocs;
  private boolean[] isVolatile;

  private final boolean mostlyVolatile;
  private final boolean plainUpdates;
  private boolean startAndJoin;
  private boolean monitors;
  private boolean reentrant;

  private RandomPrograms(
      Random rnd, int maxAccesses, boolean mostlyVolatile, boolean plainUpdates) {
    this.rnd = rnd;
    this.maxAccesses = maxAccesses;
    this.mostlyVolatile = mostlyVolatile;
    this.plainUpdates = plainUpdates;
  }

  /** Generates the program determined by {@code seed}. */
  public static Program generate(long seed, int maxAccesses) {
    return generate(seed, maxAccesses, false);
  }

  /**
   * As {@link #generate(long, int)}. With {@code mostlyVolatile} two of three locations are
   * volatile and the program has three or four threads, so that executions differ in their
   * synchronization order more often.
   */
  public static Program generate(long seed, int maxAccesses, boolean mostlyVolatile) {
    return new RandomPrograms(new Random(seed), maxAccesses, mostlyVolatile, false)
        .program("random-" + seed);
  }

  /**
   * As {@link #generate(long, int)} for the mode {@code null}; the mode {@code "volatile"} is
   * {@link #generate(long, int, boolean)} with mostly volatile locations; in the mode
   * {@code "updates"} compare-and-exchange is twice as frequent and also placed on plain
   * locations; in the mode {@code "threads"} two of three threads other than the first are
   * started by an earlier thread, at a random position or in a branch of a conditional, and two
   * of three started threads are joined later by the thread that starts them; in the mode
   * {@code "monitors"} every thread gets up to two blocks over one or two monitors, each
   * around a random range of its statements or around the first branch of a conditional
   * (blocks may be nested, and a program may have runs that do not finish); the mode
   * {@code "all"} combines the last two. With {@code "reentrant"} blocks are placed as with
   * {@code "monitors"}, more of them, and a block may contain a block of the same monitor.
   */
  public static Program generate(long seed, int maxAccesses, String mode) {
    RandomPrograms g =
        new RandomPrograms(
            new Random(seed), maxAccesses, "volatile".equals(mode), "updates".equals(mode));
    g.startAndJoin = "threads".equals(mode) || "all".equals(mode);
    g.monitors = "monitors".equals(mode) || "all".equals(mode) || "reentrant".equals(mode);
    g.reentrant = "reentrant".equals(mode);
    return g.program("random-" + seed);
  }

  private Program program(String name) {
    numLocs = 2 + rnd.nextInt(2);
    isVolatile = new boolean[numLocs];
    int[] initial = new int[numLocs];
    List<String> locs = new ArrayList<>();
    for (int x = 0; x < numLocs; x++) {
      isVolatile[x] = mostlyVolatile ? rnd.nextInt(3) != 0 : rnd.nextInt(3) == 0;
      initial[x] = rnd.nextInt(5) == 0 ? 1 : 0;
      locs.add("x" + x);
    }
    int numThreads = (mostlyVolatile ? 3 : 2) + rnd.nextInt(2);
    List<List<Stmt>> threads = new ArrayList<>();
    for (int t = 0; t < numThreads; t++) {
      threads.add(new ArrayList<>());
    }
    // Every thread gets one access; the remaining ones go to random threads.
    List<List<String>> regs = new ArrayList<>();
    for (int t = 0; t < numThreads; t++) {
      regs.add(new ArrayList<>());
      threads.get(t).add(statement(regs.get(t), true));
    }
    while (accesses < maxAccesses && rnd.nextInt(8) != 0) {
      int t = rnd.nextInt(numThreads);
      threads.get(t).add(statement(regs.get(t), true));
    }
    for (int t = 1; startAndJoin && t < numThreads; t++) {
      if (rnd.nextInt(3) == 0) {
        continue;
      }
      int p = t >= 2 && rnd.nextInt(4) == 0 ? t - 1 : 0;
      List<Stmt> body = threads.get(p);
      boolean join = rnd.nextInt(3) != 0;
      int at = rnd.nextInt(body.size() + 1);
      if (!regs.get(p).isEmpty() && rnd.nextInt(4) == 0) {
        Expr cond = Expr.bin(Expr.Op.EQ, Expr.reg(pick(regs.get(p))), Expr.konst(rnd.nextInt(2)));
        List<Stmt> branch =
            join ? List.of(new Stmt.Start(t), new Stmt.Join(t)) : List.of(new Stmt.Start(t));
        body.add(at, new Stmt.If(cond, branch, List.of()));
      } else {
        body.add(at, new Stmt.Start(t));
        if (join) {
          body.add(at + 1 + rnd.nextInt(body.size() - at), new Stmt.Join(t));
        }
      }
    }
    int numMonitors = reentrant ? 1 + rnd.nextInt(3) / 2 : 1 + rnd.nextInt(2);
    for (int t = 0; monitors && t < numThreads; t++) {
      List<Stmt> body = threads.get(t);
      for (int i = reentrant ? 1 + rnd.nextInt(3) : rnd.nextInt(3); i > 0; i--) {
        int from = rnd.nextInt(body.size());
        int m = rnd.nextInt(numMonitors);
        if (body.get(from) instanceof Stmt.If f && rnd.nextBoolean()) {
          if (reentrant || !locks(f.thenBranch(), m)) {
            body.set(from, new Stmt.If(f.cond(), List.of(new Stmt.Sync(m, f.thenBranch())), f.elseBranch()));
          }
          continue;
        }
        int to = from + 1 + rnd.nextInt(body.size() - from);
        List<Stmt> inner = new ArrayList<>(body.subList(from, to));
        if (reentrant || !locks(inner, m)) {
          body.subList(from, to).clear();
          body.add(from, new Stmt.Sync(m, inner));
        }
      }
    }
    return new Program(name, threads, locs, isVolatile, initial, null, false);
  }

  private static boolean locks(List<Stmt> body, int m) {
    for (Stmt s : body) {
      if (s instanceof Stmt.If f && (locks(f.thenBranch(), m) || locks(f.elseBranch(), m))
          || s instanceof Stmt.Sync y && (y.monitor() == m || locks(y.body(), m))) {
        return true;
      }
    }
    return false;
  }

  private Stmt statement(List<String> regs, boolean allowIf) {
    // Without a register the thread loads (or stores a constant); with one it mostly uses it:
    // kinds 0-2 conditional, 3-4 load, 5-8 store, 9 compare-and-exchange.
    int kind = regs.isEmpty() ? 3 + rnd.nextInt(4) : rnd.nextInt(10);
    if (allowIf && kind < 3 && accesses + 1 < maxAccesses) {
      Expr cond =
          Expr.bin(Expr.Op.EQ, Expr.reg(pick(regs)), Expr.konst(rnd.nextInt(3)));
      List<String> inner = new ArrayList<>(regs);
      List<Stmt> thenBranch = List.of(statement(inner, false));
      List<Stmt> elseBranch =
          rnd.nextBoolean() && accesses < maxAccesses
              ? List.of(statement(new ArrayList<>(regs), false))
              : List.of();
      return new Stmt.If(cond, thenBranch, elseBranch);
    }
    accesses++;
    int loc = rnd.nextInt(numLocs);
    if (kind < 5 || regs.isEmpty() && kind < 6) {
      String reg = "r" + nextReg++;
      regs.add(reg);
      return new Stmt.Load(reg, loc);
    }
    if (kind == 9 && isVolatile[loc] || plainUpdates && kind >= 8) {
      String reg = "r" + nextReg++;
      Stmt s = new Stmt.Cax(reg, loc, Expr.konst(rnd.nextInt(2)), value(regs));
      regs.add(reg);
      return s;
    }
    return new Stmt.Store(loc, value(regs));
  }

  private Expr value(List<String> regs) {
    int kind = regs.isEmpty() ? 0 : rnd.nextInt(6);
    switch (kind) {
      case 0:
        return Expr.konst(1 + rnd.nextInt(2));
      case 1:
      case 2:
      case 3:
        return Expr.reg(pick(regs));
      case 4:
        return Expr.bin(Expr.Op.BOR, Expr.reg(pick(regs)), Expr.konst(1));
      default:
        return Expr.bin(Expr.Op.ADD, Expr.reg(pick(regs)), Expr.konst(1));
    }
  }

  private String pick(List<String> regs) {
    return regs.get(rnd.nextInt(regs.size()));
  }
}
