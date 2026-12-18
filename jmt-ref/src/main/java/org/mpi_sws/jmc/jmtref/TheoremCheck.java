package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tests, on one program, the statements that relate valid executions to stage states. Validity
 * is decided by the search for a justification ({@link Justifier}); the stage states are computed
 * by {@link StageSearch}. The statements:
 *
 * <ol>
 *   <li><em>forward form</em>: an execution is valid iff it is the execution of a reachable
 *       accepting stage state;
 *   <li><em>reachable executions are valid</em>: the execution of every reachable stage state is
 *       valid;
 *   <li><em>single writes</em>: an execution is valid iff it has a justification in which every
 *       stage commits either one write that is not a read, or a set of reads;
 *   <li><em>step data</em>: two reachable states with the same step data have the same
 *       successors;
 *   <li><em>accepting data</em>: two reachable accepting states with the same data have the same
 *       execution.
 * </ol>
 *
 * <p>Command line: {@code TheoremCheck <programs> <first seed> [max accesses] [max states]
 * [omitted condition or "none"] ["volatile"]} checks randomly generated programs and prints the first violations and a
 * summary. With an omitted condition (see {@link StageSearch}) violations are expected.
 */
public final class TheoremCheck {

  /** The statements, in the order of the class comment. */
  public enum Statement {
    FORWARD_FORM,
    REACHABLE_VALID,
    SINGLE_WRITES,
    STEP_DATA,
    ACCEPTING_DATA
  }

  /** The outcome for one program. */
  public record Outcome(
      boolean complete,
      int executions,
      int wellBehaved,
      int valid,
      int states,
      List<String> violations) {}

  private TheoremCheck() {}

  /**
   * Checks all statements on one program.
   *
   * @param maxStates bound on the number of reachable stage states; if it is exceeded the outcome
   *     is incomplete and only the single-writes statement was checked
   */
  public static Outcome check(Program program, int omega, int maxStates) {
    return check(program, omega, maxStates, null);
  }

  /** As {@link #check(Program, int, int)}, with one condition of the stage states left out. */
  static Outcome check(Program program, int omega, int maxStates, String omitted) {
    List<Exec> all = Executions.enumerate(program, omega);
    Justifier any = new Justifier(all);
    Justifier singleWrites = new Justifier(all, Justifier.Batches.SINGLE_WRITES);
    List<String> violations = new ArrayList<>();
    boolean[] valid = new boolean[all.size()];
    int numValid = 0;
    int wellBehaved = 0;
    for (int i = 0; i < all.size(); i++) {
      wellBehaved += all.get(i).isWellBehaved() ? 1 : 0;
      valid[i] = any.isValid(all.get(i));
      numValid += valid[i] ? 1 : 0;
      if (valid[i] != singleWrites.isValid(all.get(i))) {
        violations.add(Statement.SINGLE_WRITES + " execution " + i);
      }
    }
    StageSearch search = new StageSearch(all, maxStates, omitted);
    if (!search.run()) {
      return new Outcome(false, all.size(), wellBehaved, numValid, maxStates, violations);
    }
    boolean[] accepted = new boolean[all.size()];
    boolean[] reached = new boolean[all.size()];
    Map<List<Object>, Set<StageSearch.State>> byStepData = new HashMap<>();
    Map<List<Object>, Integer> byData = new HashMap<>();
    for (StageSearch.State s : search.reachable()) {
      reached[s.exec()] = true;
      Set<StageSearch.State> succ = search.successors(s);
      Set<StageSearch.State> other = byStepData.putIfAbsent(search.data(s, true), succ);
      if (other != null && !other.equals(succ)) {
        violations.add(Statement.STEP_DATA + " state " + s);
      }
      if (search.isAccepting(s)) {
        accepted[s.exec()] = true;
        Integer exec = byData.putIfAbsent(search.data(s, false), s.exec());
        if (exec != null && exec != s.exec()) {
          violations.add(Statement.ACCEPTING_DATA + " state " + s);
        }
      }
    }
    for (int i = 0; i < all.size(); i++) {
      if (valid[i] != accepted[i]) {
        violations.add(
            Statement.FORWARD_FORM + " execution " + i + " valid=" + valid[i]
                + " accepted=" + accepted[i]);
      }
      if (reached[i] && !valid[i]) {
        violations.add(Statement.REACHABLE_VALID + " execution " + i);
      }
    }
    return new Outcome(
        true, all.size(), wellBehaved, numValid, search.reachable().size(), violations);
  }

  /** Entry point. */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long firstSeed = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 200_000;
    String omitted = args.length > 4 && !args[4].equals("none") ? args[4] : null;
    boolean mostlyVolatile = args.length > 5 && args[5].equals("volatile");
    int complete = 0;
    int incomplete = 0;
    int rejected = 0;
    int failed = 0;
    long executions = 0;
    long valid = 0;
    long invalid = 0;
    long wellBehaved = 0;
    int withInvalid = 0;
    long states = 0;
    Set<Integer> shapes = new HashSet<>();
    for (long seed = firstSeed; seed < firstSeed + programs; seed++) {
      Program program = RandomPrograms.generate(seed, maxAccesses, mostlyVolatile);
      Outcome o;
      try {
        o = check(program, 4, maxStates, omitted);
      } catch (IllegalArgumentException e) {
        rejected++;
        continue;
      }
      if (o.complete()) {
        complete++;
        states += o.states();
      } else {
        incomplete++;
      }
      executions += o.executions();
      valid += o.valid();
      invalid += o.executions() - o.valid();
      wellBehaved += o.wellBehaved();
      withInvalid += o.executions() > o.valid() ? 1 : 0;
      shapes.add(o.executions() * 1000 + o.valid());
      if (!o.violations().isEmpty()) {
        failed++;
        if (failed <= 3) {
          for (String v : o.violations().subList(0, Math.min(3, o.violations().size()))) {
            System.out.println("VIOLATION seed=" + seed + " " + v);
          }
          System.out.println("  program: " + program.threads());
        }
      }
    }
    System.out.printf(
        "omitted=%s programs=%d complete=%d incomplete=%d rejected=%d with-violations=%d "
            + "with-invalid=%d executions=%d well-behaved=%d valid=%d invalid=%d "
            + "stage-states=%d distinct-shapes=%d%n",
        omitted, programs, complete, incomplete, rejected, failed, withInvalid, executions,
        wellBehaved, valid, invalid, states, shapes.size());
    if (failed > 0) {
      System.exit(1);
    }
  }
}
