package org.mpi_sws.jmc.jmtref;

import java.util.List;

/**
 * A statement of a sequential program. Locations are indices into {@link Program#locs}; the
 * access mode of a load, store or compare-and-exchange is determined by its location.
 */
public sealed interface Stmt {

  /** {@code reg := expr}. Emits no event. */
  record Assign(String reg, Expr expr) implements Stmt {}

  /** {@code store(loc, expr)}. Emits a write event. */
  record Store(int loc, Expr expr) implements Stmt {}

  /** {@code reg := load(loc)}. Emits a read event. */
  record Load(String reg, int loc) implements Stmt {}

  /**
   * {@code reg := cax(loc, expected, update)}: {@code reg} receives the value read; if it equals
   * {@code expected}, the statement emits one update event writing {@code update}, otherwise one
   * read event.
   */
  record Cax(String reg, int loc, Expr expected, Expr update) implements Stmt {}

  /**
   * {@code start(thread)}: starts another thread. Emits a start event, which synchronizes with
   * the first action of the started thread.
   */
  record Start(int thread) implements Stmt {}

  /**
   * {@code join(thread)}: waits until a thread started earlier by the same thread has finished.
   * Emits a join event; the last action of the joined thread synchronizes with it.
   */
  record Join(int thread) implements Stmt {}

  /**
   * {@code sync(monitor) { body }}: emits a lock event, executes the body, and emits an unlock
   * event. Between the two events no other thread has a lock event of the monitor. The body
   * may contain a block of the same monitor.
   */
  record Sync(int monitor, List<Stmt> body) implements Stmt {}

  /**
   * {@code try(monitor) { body } else { otherwise }}: a lock attempt. If no other thread is
   * inside a block of the monitor, it emits a lock event, executes the body, and emits an unlock
   * event, like {@link Sync}. Otherwise it emits a failure event and executes {@code otherwise}.
   * It never waits. An attempt inside a block of the same monitor of its thread succeeds.
   */
  record Try(int monitor, List<Stmt> body, List<Stmt> otherwise) implements Stmt {}

  /**
   * The end of a block of {@code monitor}: emits the unlock event. Not written in programs; a
   * thread executes it after the body of a {@link Sync}.
   */
  record Unlock(int monitor) implements Stmt {}

  /** {@code if cond then thenBranch else elseBranch}. Emits no event. */
  record If(Expr cond, List<Stmt> thenBranch, List<Stmt> elseBranch) implements Stmt {}
}
