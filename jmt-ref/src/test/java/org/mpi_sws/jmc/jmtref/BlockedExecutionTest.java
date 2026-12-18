package org.mpi_sws.jmc.jmtref;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Programs with executions in which a thread ends before a block or a join it cannot execute:
 * the numbers of consistent and of valid executions, derived by hand, when only executions
 * with finished threads count and when the others count too.
 */
class BlockedExecutionTest {

  private static final int OMEGA = 4;

  private static Program program(List<List<Stmt>> threads) {
    return new Program(
        "blocked", threads, List.of("x"), new boolean[] {false}, new int[] {0}, null, false);
  }

  private static void expect(Program program, boolean blocked, int consistent, int valid) {
    Main.Result r = Main.check(program, OMEGA, false, true, blocked);
    assertEquals(consistent, r.consistent(), "consistent executions, blocked " + blocked);
    assertEquals(valid, r.valid(), "valid executions, blocked " + blocked);
  }

  /**
   * {@code a = x; if (a == 0) sync(m) { start(1); join(1) }} with thread 1 running {@code
   * sync(m) {}}, and a third thread running {@code x = 1}. With {@code a = 0} thread 0 waits for
   * thread 1 inside the block and thread 1 waits for the monitor. With {@code a = 1} all
   * threads finish, and the read is not well-behaved: the execution is valid only if the one
   * with waiting threads is its first stage.
   */
  @Test
  void validOnlyWithAWaitingStage() {
    Program p =
        program(
            List.of(
                List.of(
                    new Stmt.Load("a", 0),
                    new Stmt.If(
                        Expr.bin(Expr.Op.EQ, Expr.reg("a"), Expr.konst(0)),
                        List.of(new Stmt.Sync(0, List.of(new Stmt.Start(1), new Stmt.Join(1)))),
                        List.of())),
                List.of(new Stmt.Sync(0, List.of())),
                List.of(new Stmt.Store(0, Expr.konst(1)))));
    expect(p, false, 1, 0);
    expect(p, true, 2, 2);
  }

  /**
   * Two threads that enter two monitors in opposite orders. Two executions in which one thread
   * runs before the other; and the two threads wait for each other, each inside its first
   * block, with two orders of the two lock events.
   */
  @Test
  void twoMonitorsInOppositeOrders() {
    Program p =
        program(
            List.of(
                List.of(new Stmt.Sync(0, List.of(new Stmt.Sync(1, List.of())))),
                List.of(new Stmt.Sync(1, List.of(new Stmt.Sync(0, List.of()))))));
    expect(p, false, 2, 2);
    expect(p, true, 4, 4);
  }

  /**
   * {@code sync(m) { start(1); join(1) }} with thread 1 running {@code sync(m) { x = 1 }}: no
   * execution in which the threads finish, one in which both wait.
   */
  @Test
  void joinInsideTheBlockTheJoinedThreadNeeds() {
    Program p =
        program(
            List.of(
                List.of(new Stmt.Sync(0, List.of(new Stmt.Start(1), new Stmt.Join(1)))),
                List.of(new Stmt.Sync(0, List.of(new Stmt.Store(0, Expr.konst(1)))))));
    expect(p, false, 0, 0);
    expect(p, true, 1, 1);
  }

  /**
   * As before with a lock attempt in thread 1: the attempt fails, thread 1 finishes, and no
   * thread waits.
   */
  @Test
  void attemptNeverWaits() {
    Program p =
        program(
            List.of(
                List.of(new Stmt.Sync(0, List.of(new Stmt.Start(1), new Stmt.Join(1)))),
                List.of(new Stmt.Try(0, List.of(), List.of()))));
    expect(p, false, 1, 1);
    expect(p, true, 1, 1);
  }

  /**
   * A lock attempt beside a thread that ends inside a block: {@code sync(m) { start(1);
   * join(1) }} with thread 1 running {@code sync(m) {}}, and a third thread running {@code
   * try(m) {} else {}}. The attempt locks before the block of thread 0, or fails inside it,
   * which has no unlock event.
   */
  @Test
  void attemptBesideABlockWithoutUnlock() {
    Program p =
        program(
            List.of(
                List.of(new Stmt.Sync(0, List.of(new Stmt.Start(1), new Stmt.Join(1)))),
                List.of(new Stmt.Sync(0, List.of())),
                List.of(new Stmt.Try(0, List.of(), List.of()))));
    expect(p, false, 0, 0);
    expect(p, true, 2, 2);
  }
}
