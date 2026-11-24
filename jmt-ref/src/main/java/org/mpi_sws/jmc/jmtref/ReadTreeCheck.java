package org.mpi_sws.jmc.jmtref;

import java.util.ArrayList;
import java.util.List;

/**
 * Experiment on a tree of valid executions, for programs without synchronization actions.
 *
 * <p>A read is <em>unjustified</em> if its source is not happens-before-earlier, and reads its
 * <em>default</em> source otherwise. For an execution {@code T} and an unjustified read {@code r}
 * of {@code T}, the execution {@code T \ r} is the execution in which the other unjustified reads
 * of {@code T} read the same writes with the same values and every other read reads its default
 * source; it may not exist.
 *
 * <p>A <em>local step</em> from {@code S} to {@code T} at {@code r} holds if {@code S = T \ r},
 * {@code r} and its source {@code w} in {@code T} are actions of {@code S}, {@code w} has one
 * value in both, the default source of {@code r} in {@code S} is an action of {@code T} with the
 * same value, and happens-before agrees on these keys, the unjustified reads of {@code T} and
 * their sources.
 *
 * <p>The experiment tests three statements against the valid executions: every valid execution
 * with an unjustified read has a local step from a valid execution; a local step from a valid
 * execution leads to a valid execution; a local step into a valid execution starts from a valid
 * execution.
 */
public final class ReadTreeCheck {

  private ReadTreeCheck() {}

  private static boolean sameValue(Exec x, Exec y, int key) {
    if (key == 0) {
      return true;
    }
    long bit = 1L << key;
    return (x.writes & y.writes & bit) != 0 && x.value[x.eventOf[key]] == y.value[y.eventOf[key]];
  }

  /** Whether {@code s} is {@code t \ r}. */
  static boolean isWithout(Exec s, Exec t, int r) {
    long rest = t.unjustified & ~(1L << r);
    if (s.unjustified != rest) {
      return false;
    }
    for (long m = rest; m != 0; m &= m - 1) {
      int q = Long.numberOfTrailingZeros(m);
      int src = t.source[t.eventOf[q]];
      if (s.source[s.eventOf[q]] != src || !sameValue(s, t, src)) {
        return false;
      }
    }
    return true;
  }

  /** Whether a local step leads from {@code s} to {@code t} at the read {@code r}. */
  static boolean isLocalStep(Exec s, Exec t, int r) {
    long bit = 1L << r;
    if ((t.unjustified & bit) == 0 || !isWithout(s, t, r) || (s.actions & bit) == 0) {
      return false;
    }
    int w = t.source[t.eventOf[r]];
    int u = s.source[s.eventOf[r]];
    if ((s.actions & (1L << w)) == 0 || !sameValue(s, t, w)) {
      return false;
    }
    if ((t.actions & (1L << u)) == 0 || !sameValue(s, t, u)) {
      return false;
    }
    long pinned = t.unjustified | (1L << w) | (1L << u);
    for (long m = t.unjustified; m != 0; m &= m - 1) {
      int q = Long.numberOfTrailingZeros(m);
      pinned |= 1L << t.source[t.eventOf[q]];
    }
    for (long m = pinned & ~1L; m != 0; m &= m - 1) {
      int q = Long.numberOfTrailingZeros(m);
      if ((s.hbOf(q) & pinned) != (t.hbOf(q) & pinned)) {
        return false;
      }
    }
    return true;
  }

  /** Entry point: {@code <programs> <first seed> [max accesses] [max states]}. */
  public static void main(String[] args) {
    int programs = Integer.parseInt(args[0]);
    long first = Long.parseLong(args[1]);
    int maxAccesses = args.length > 2 ? Integer.parseInt(args[2]) : 6;
    int maxStates = args.length > 3 ? Integer.parseInt(args[3]) : 100_000;
    int complete = 0;
    long executions = 0;
    long valid = 0;
    long validWithUnjustified = 0;
    long noValidParent = 0;
    long severalWithout = 0;
    long localSteps = 0;
    long stepsFromValid = 0;
    long stepsFromValidToInvalid = 0;
    long stepsIntoValid = 0;
    long stepsIntoValidFromInvalid = 0;
    long severalParents = 0;
    long largestReadFails = 0;
    List<String> noParentExamples = new ArrayList<>();
    List<String> forwardExamples = new ArrayList<>();
    List<String> backwardExamples = new ArrayList<>();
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
      boolean[] isValid = new boolean[all.size()];
      for (StageSearch.State s : search.reachable()) {
        isValid[s.exec()] = true;
      }
      for (int j = 0; j < all.size(); j++) {
        Exec t = all.get(j);
        executions++;
        if (isValid[j]) {
          valid++;
        }
        if (t.unjustified == 0) {
          continue;
        }
        if (isValid[j]) {
          validWithUnjustified++;
        }
        int validParents = 0;
        int largest = -1;
        boolean largestValid = false;
        for (long m = t.unjustified; m != 0; m &= m - 1) {
          int r = Long.numberOfTrailingZeros(m);
          int without = 0;
          for (int i = 0; i < all.size(); i++) {
            Exec s = all.get(i);
            if (isWithout(s, t, r)) {
              without++;
            }
            if (!isLocalStep(s, t, r)) {
              continue;
            }
            localSteps++;
            if (isValid[i]) {
              stepsFromValid++;
              if (!isValid[j]) {
                stepsFromValidToInvalid++;
                if (forwardExamples.size() < 10) {
                  forwardExamples.add("seed " + seed + " execution " + i + " to " + j
                      + " read " + r);
                }
              }
            }
            if (isValid[j]) {
              stepsIntoValid++;
              if (isValid[i]) {
                validParents++;
              } else {
                stepsIntoValidFromInvalid++;
                if (backwardExamples.size() < 10) {
                  backwardExamples.add("seed " + seed + " execution " + i + " to " + j
                      + " read " + r);
                }
              }
              if (r > largest) {
                largest = r;
                largestValid = isValid[i];
              }
            }
          }
          if (without > 1) {
            severalWithout++;
          }
        }
        if (isValid[j]) {
          if (validParents == 0) {
            noValidParent++;
            if (noParentExamples.size() < 10) {
              noParentExamples.add("seed " + seed + " execution " + j);
            }
          }
          if (validParents > 1) {
            severalParents++;
          }
          if (!largestValid) {
            largestReadFails++;
          }
        }
      }
    }
    System.out.println("programs without synchronization actions, search complete: " + complete);
    System.out.println("  executions: " + executions + ", valid: " + valid);
    System.out.println("  valid with an unjustified read: " + validWithUnjustified);
    System.out.println("  of these, without a local step from a valid execution: "
        + noValidParent);
    System.out.println("  of these, with local steps from several valid executions: "
        + severalParents);
    System.out.println("  pairs (T, r) with several executions T \\\\ r: " + severalWithout);
    System.out.println("  local steps: " + localSteps);
    System.out.println("  local steps from a valid execution: " + stepsFromValid
        + ", to an execution that is not valid: " + stepsFromValidToInvalid);
    System.out.println("  local steps into a valid execution: " + stepsIntoValid
        + ", from an execution that is not valid: " + stepsIntoValidFromInvalid);
    System.out.println("  the local step at the largest read starts from an execution that is"
        + " not valid: " + largestReadFails);
    System.out.println("valid, no local step from a valid execution: " + noParentExamples);
    System.out.println("local step from valid to not valid: " + forwardExamples);
    System.out.println("local step from not valid to valid: " + backwardExamples);
  }
}
