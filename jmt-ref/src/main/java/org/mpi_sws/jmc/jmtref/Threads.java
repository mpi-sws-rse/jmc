package org.mpi_sws.jmc.jmtref;

import java.util.List;

/** The start structure of a program: which thread starts which. */
final class Threads {

  private Threads() {}

  /**
   * For each thread, the thread that contains its start statements, or -1 if no statement
   * starts it (then it runs from the beginning).
   *
   * @throws IllegalArgumentException if a thread is started by two threads, by itself or by a
   *     thread with a greater identifier, or is joined by a thread other than the one starting it
   */
  static int[] parents(Program program) {
    int n = program.threads().size();
    int[] parent = new int[n];
    java.util.Arrays.fill(parent, -1);
    for (int t = 0; t < n; t++) {
      collect(program.threads().get(t), t, parent, true);
    }
    for (int t = 0; t < n; t++) {
      collect(program.threads().get(t), t, parent, false);
    }
    return parent;
  }

  /**
   * The number of monitors of a program: one more than the greatest monitor of a block. A block
   * may contain a block of the same monitor.
   *
   * @throws IllegalArgumentException if a block contains a block of the same monitor
   */
  static int monitors(Program program) {
    int count = 0;
    for (List<Stmt> body : program.threads()) {
      count = Math.max(count, monitors(body, 0L));
    }
    return count;
  }

  private static int monitors(List<Stmt> body, long held) {
    int count = 0;
    for (Stmt s : body) {
      if (s instanceof Stmt.If f) {
        count = Math.max(count, Math.max(monitors(f.thenBranch(), held), monitors(f.elseBranch(), held)));
      } else if (s instanceof Stmt.Sync y) {
        count = Math.max(count, y.monitor() + 1);
        count = Math.max(count, monitors(y.body(), held | (1L << y.monitor())));
      } else if (s instanceof Stmt.Try y) {
        count = Math.max(count, y.monitor() + 1);
        count = Math.max(count, monitors(y.body(), held | (1L << y.monitor())));
        count = Math.max(count, monitors(y.otherwise(), held));
      }
    }
    return count;
  }

  private static void collect(List<Stmt> body, int t, int[] parent, boolean starts) {
    for (Stmt s : body) {
      if (s instanceof Stmt.If f) {
        collect(f.thenBranch(), t, parent, starts);
        collect(f.elseBranch(), t, parent, starts);
      } else if (s instanceof Stmt.Sync y) {
        collect(y.body(), t, parent, starts);
      } else if (s instanceof Stmt.Try y) {
        collect(y.body(), t, parent, starts);
        collect(y.otherwise(), t, parent, starts);
      } else if (starts && s instanceof Stmt.Start st) {
        int u = st.thread();
        if (u <= t || u >= parent.length || parent[u] >= 0 && parent[u] != t) {
          throw new IllegalArgumentException("thread " + u + " cannot be started by " + t);
        }
        parent[u] = t;
      } else if (!starts && s instanceof Stmt.Join j) {
        if (j.thread() < 0 || j.thread() >= parent.length || parent[j.thread()] != t) {
          throw new IllegalArgumentException("thread " + j.thread() + " cannot be joined by " + t);
        }
      }
    }
  }
}
