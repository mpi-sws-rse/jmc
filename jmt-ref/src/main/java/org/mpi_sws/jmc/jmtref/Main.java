package org.mpi_sws.jmc.jmtref;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Command line of the reference checker.
 *
 * <pre>
 * jmt-ref [--omega N] [--single] [--count] file.java.litmus...
 * </pre>
 *
 * <p>For every test it prints {@code Observation <name> <verdict>}, where the verdict of an
 * {@code exists} condition is {@code Sometimes} if some valid execution satisfies it and
 * {@code Never} otherwise. With {@code --single} the causality requirements are skipped: every
 * consistent execution counts. With {@code --count} it also prints the numbers of consistent,
 * well-behaved and valid executions (this decides validity of every execution). If the test file
 * has a comment {@code // RESULT: <verdict>} or {@code // IGNORED_RESULT: <verdict>}, the line is
 * prefixed with {@code [ OK ]} or {@code [FAIL]}.
 */
public final class Main {

  private static final Pattern EXPECTED = Pattern.compile("//\\s*(?:IGNORED_)?RESULT:\\s*(\\w+)");

  private Main() {}

  /** The result of checking one program. */
  public record Result(String verdict, int consistent, int wellBehaved, int valid, int matching) {}

  /**
   * Checks a program.
   *
   * @param single skip the causality requirements
   * @param count decide validity of every execution and fill the counts (otherwise -1)
   */
  public static Result check(Program program, int omega, boolean single, boolean count) {
    return check(program, omega, single, count, false);
  }

  /**
   * As {@link #check(Program, int, boolean, boolean)}. With {@code blocked} the executions in
   * which threads end before a block or a join they cannot execute count as executions, as
   * targets and in justifications.
   */
  public static Result check(
      Program program, int omega, boolean single, boolean count, boolean blocked) {
    if (program.universal()) {
      throw new UnsupportedOperationException("forall condition");
    }
    List<Exec> all = Executions.enumerate(program, omega, blocked);
    Justifier justifier = new Justifier(all);
    List<Exec> matching = new ArrayList<>();
    int wellBehaved = 0;
    for (Exec e : all) {
      if (e.isWellBehaved()) {
        wellBehaved++;
      }
      if (program.condition() == null || program.condition().eval(e::register, omega) != 0) {
        matching.add(e);
      }
    }
    int valid = -1;
    if (count) {
      valid = 0;
      for (Exec e : all) {
        if (justifier.isValid(e)) {
          valid++;
        }
      }
    }
    boolean found = false;
    for (Exec e : matching) {
      if (single || justifier.isValid(e)) {
        found = true;
        break;
      }
    }
    return new Result(found ? "Sometimes" : "Never", all.size(), wellBehaved, valid, matching.size());
  }

  /** Entry point. */
  public static void main(String[] args) throws IOException {
    int omega = 8;
    boolean single = false;
    boolean count = false;
    List<String> files = new ArrayList<>();
    for (int i = 0; i < args.length; i++) {
      switch (args[i]) {
        case "--omega":
          omega = Integer.parseInt(args[++i]);
          break;
        case "--single":
          single = true;
          break;
        case "--count":
          count = true;
          break;
        default:
          files.add(args[i]);
          break;
      }
    }
    if (omega < 4 || omega > 31) {
      throw new IllegalArgumentException("--omega must be between 4 and 31");
    }
    int failures = 0;
    for (String file : files) {
      String text = Files.readString(Path.of(file));
      Matcher m = EXPECTED.matcher(text);
      String expected = m.find() ? m.group(1) : null;
      long start = System.nanoTime();
      String name = Path.of(file).getFileName().toString();
      try {
        Program program = Litmus.parse(text);
        name = program.name();
        Result r = check(program, omega, single, count);
        String tag = "";
        if (expected != null) {
          boolean ok = expected.equals(r.verdict());
          tag = ok ? "[ OK ] " : "[FAIL] ";
          failures += ok ? 0 : 1;
        }
        String counts =
            " consistent=" + r.consistent() + " well-behaved=" + r.wellBehaved()
                + " matching=" + r.matching() + (count ? " valid=" + r.valid() : "");
        System.out.printf(
            "%sObservation %s %s%s %.2fs%n",
            tag, name, r.verdict(), counts, (System.nanoTime() - start) / 1e9);
      } catch (UnsupportedOperationException e) {
        System.out.println("[skip] Unsupported " + name + ": " + e.getMessage());
      }
    }
    if (failures > 0) {
      System.exit(1);
    }
  }
}
