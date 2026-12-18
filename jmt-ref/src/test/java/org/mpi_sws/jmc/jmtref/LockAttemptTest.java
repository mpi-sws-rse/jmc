package org.mpi_sws.jmc.jmtref;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Programs with lock attempts: the numbers of consistent and of valid executions, derived by
 * hand from the definitions. Executions that differ only in the position of a failure event
 * are the same execution.
 */
class LockAttemptTest {

  private static final int OMEGA = 4;

  private static Stmt set(String reg, int value) {
    return new Stmt.Assign(reg, Expr.konst(value));
  }

  private static Stmt block(Stmt... body) {
    return new Stmt.Sync(0, List.of(body));
  }

  private static Stmt attempt(List<Stmt> body, List<Stmt> otherwise) {
    return new Stmt.Try(0, body, otherwise);
  }

  /** One monitor and one plain location {@code x} with initial value 0. */
  private static void expect(int executions, List<Stmt> first, List<Stmt> second) {
    Program program =
        new Program(
            "attempt", List.of(first, second), List.of("x"), new boolean[] {false}, new int[] {0},
            null, false);
    Main.Result r = Main.check(program, OMEGA, false, true);
    assertEquals(executions, r.consistent(), "consistent executions");
    assertEquals(executions, r.valid(), "valid executions");
  }

  /**
   * A block and an attempt in two threads: the attempt locks before or after the block, or fails
   * inside it.
   */
  @Test
  void attemptBesideBlock() {
    expect(3, List.of(block()), List.of(attempt(List.of(set("o", 1)), List.of(set("o", 2)))));
  }

  /** The thread of the attempt starts after the block: the attempt cannot fail. */
  @Test
  void attemptAfterBlock() {
    expect(
        1,
        List.of(block(), new Stmt.Start(1), new Stmt.Join(1)),
        List.of(attempt(List.of(set("o", 1)), List.of(set("o", 2)))));
  }

  /** The thread of the attempt starts and ends inside the block: the attempt fails. */
  @Test
  void attemptInsideBlock() {
    expect(
        1,
        List.of(block(new Stmt.Start(1), new Stmt.Join(1))),
        List.of(attempt(List.of(set("o", 1)), List.of(set("o", 2)))));
  }

  /** A thread inside a block attempts the monitor again: the attempt locks. */
  @Test
  void attemptByHolder() {
    List<Stmt> body = List.of(block(attempt(List.of(), List.of(set("o", 1)))));
    expect(2, body, body);
  }

  /**
   * Two attempts: both lock, in two orders, or one fails inside the block of the other. Both
   * cannot fail, since a thread whose attempt fails has no block.
   */
  @Test
  void twoAttempts() {
    List<Stmt> body = List.of(attempt(List.of(), List.of()));
    expect(4, body, body);
  }

  /**
   * A failure event gives no happens-before edge. The reader locks before the writer and reads
   * 0, or after it and reads 1; or its attempt fails and it reads 0 or, in a data race, 1.
   */
  @Test
  void failedAttemptDoesNotOrder() {
    expect(
        4,
        List.of(block(new Stmt.Store(0, Expr.konst(1)))),
        List.of(
            attempt(List.of(new Stmt.Load("a", 0)), List.of(new Stmt.Load("a", 0)))));
  }

  /**
   * Two blocks of one thread and a write between them. The attempt locks before the blocks
   * (the read gives 0), between them (0 or 1) or after them (1), or it fails (0 or 1). A
   * failure inside the first block and one inside the second are the same execution.
   */
  @Test
  void attemptBesideTwoBlocks() {
    expect(
        6,
        List.of(block(), new Stmt.Store(0, Expr.konst(1)), block()),
        List.of(
            attempt(List.of(new Stmt.Load("a", 0)), List.of(new Stmt.Load("a", 0)))));
  }
}
