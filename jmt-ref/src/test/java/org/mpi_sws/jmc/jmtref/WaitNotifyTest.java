package org.mpi_sws.jmc.jmtref;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Programs with wait and notifications: the numbers of consistent and of valid executions,
 * derived by hand, when only executions with finished threads count and when the executions in
 * which threads cannot go on count too. In the comments, {@code l} is the lock event of the
 * notifying thread, {@code l0}, {@code l1} are the lock events of the waiting threads and
 * {@code r0}, {@code r1} the first lock events after their waits.
 */
class WaitNotifyTest {

  private static final int OMEGA = 4;

  private static Program program(List<List<Stmt>> threads) {
    return new Program(
        "wait", threads, List.of("x"), new boolean[] {false}, new int[] {0}, null, false);
  }

  private static void expect(Program program, boolean blocked, int consistent, int valid) {
    Main.Result r = Main.check(program, OMEGA, false, true, blocked);
    assertEquals(consistent, r.consistent(), "consistent executions, blocked " + blocked);
    assertEquals(valid, r.valid(), "valid executions, blocked " + blocked);
  }

  private static List<Stmt> waiter() {
    return List.of(new Stmt.Sync(0, List.of(new Stmt.Wait(0))));
  }

  /**
   * {@code sync(m) { wait(m) }} beside {@code sync(m) { notify(m) }}. All threads finish only
   * in the order {@code l0 l r0}. With {@code l} first the notification comes before the wait
   * and the waiting thread never goes on.
   */
  @Test
  void oneWaiterOneNotification() {
    Program p = program(List.of(waiter(), List.of(new Stmt.Sync(0, List.of(new Stmt.Notify(0))))));
    expect(p, false, 1, 1);
    expect(p, true, 2, 2);
  }

  /**
   * Two waiting threads and one notification of one thread: never both go on. One goes on:
   * {@code l0 l r0} with four positions of {@code l1}, and the same with the threads exchanged.
   * None goes on: {@code l} first, two orders.
   */
  @Test
  void twoWaitersOneNotification() {
    Program p =
        program(List.of(waiter(), waiter(), List.of(new Stmt.Sync(0, List.of(new Stmt.Notify(0))))));
    expect(p, false, 0, 0);
    expect(p, true, 10, 10);
  }

  /**
   * Two waiting threads and two notifications in one block. Both go on: {@code l0}, {@code l1}
   * before {@code l} before {@code r0}, {@code r1}, four orders; which notification removes
   * which thread makes no difference. One goes on: its lock before {@code l} before the lock of
   * the other, two orders each. None: {@code l} first, two orders.
   */
  @Test
  void twoWaitersTwoNotifications() {
    Program p =
        program(
            List.of(
                waiter(),
                waiter(),
                List.of(new Stmt.Sync(0, List.of(new Stmt.Notify(0), new Stmt.Notify(0))))));
    expect(p, false, 4, 4);
    expect(p, true, 10, 10);
  }

  /** As {@link #twoWaitersTwoNotifications()} with one notification of all threads. */
  @Test
  void twoWaitersNotifyAll() {
    Program p =
        program(
            List.of(waiter(), waiter(), List.of(new Stmt.Sync(0, List.of(new Stmt.NotifyAll(0))))));
    expect(p, false, 4, 4);
    expect(p, true, 10, 10);
  }

  /**
   * {@code sync(m) { x = 1; wait(m) }} beside {@code a = x; if (a == 1) sync(m) { notify(m) }}.
   * With {@code a = 0} the first thread never goes on. With {@code a = 1} all threads finish,
   * and the read is not well-behaved: the execution is valid only if the one with the waiting
   * thread is its first stage.
   */
  @Test
  void validOnlyWithWaitingStage() {
    Program p =
        program(
            List.of(
                List.of(
                    new Stmt.Sync(0, List.of(new Stmt.Store(0, Expr.konst(1)), new Stmt.Wait(0)))),
                List.of(
                    new Stmt.Load("a", 0),
                    new Stmt.If(
                        Expr.bin(Expr.Op.EQ, Expr.reg("a"), Expr.konst(1)),
                        List.of(new Stmt.Sync(0, List.of(new Stmt.Notify(0)))),
                        List.of()))));
    expect(p, false, 1, 0);
    expect(p, true, 2, 2);
  }

  /**
   * {@code sync(m) { wait(m) }} beside {@code sync(m) { notify(m); start(2); join(2) }} with
   * thread 2 running {@code sync(m) {}}. The notifying thread never leaves its block. Either the
   * waiting thread has waited before, is notified and cannot enter the monitor again, or it
   * does not enter its block at all.
   */
  @Test
  void notifiedInsideBlockWithoutUnlock() {
    Program p =
        program(
            List.of(
                waiter(),
                List.of(
                    new Stmt.Sync(
                        0, List.of(new Stmt.Notify(0), new Stmt.Start(2), new Stmt.Join(2)))),
                List.of(new Stmt.Sync(0, List.of()))));
    expect(p, false, 0, 0);
    expect(p, true, 2, 2);
  }

  /**
   * Two waiting threads and a thread with two blocks, with locks {@code la} before {@code lb},
   * each with one notification. Both waiting threads finish iff one has {@code la} and the
   * other {@code lb} between its lock and its lock after the wait: 10 orders for each
   * assignment, 4 of them in both, so 16. Only thread 0 finishes: 5 orders with {@code l1}
   * after {@code lb}, 2 orders {@code la, {l0, l1}, lb, r0}, and none with {@code l1} before
   * {@code la} (then thread 1 could go on too); 7, and 7 with the threads exchanged. None
   * finishes: {@code la lb} first, two orders.
   */
  @Test
  void twoWaitersNotificationsInTwoBlocks() {
    Program p =
        program(
            List.of(
                waiter(),
                waiter(),
                List.of(
                    new Stmt.Sync(0, List.of(new Stmt.Notify(0))),
                    new Stmt.Sync(0, List.of(new Stmt.Notify(0))))));
    expect(p, false, 16, 16);
    expect(p, true, 32, 32);
  }

  /**
   * Both threads enter monitor 1 and inside it monitor 0; the first waits on monitor 0 and
   * keeps monitor 1, the second notifies. Either the first thread waits and the second cannot
   * enter monitor 1, or the second thread runs first and its notification is lost.
   */
  @Test
  void waitKeepsTheOtherMonitor() {
    Program p =
        program(
            List.of(
                List.of(new Stmt.Sync(1, List.of(new Stmt.Sync(0, List.of(new Stmt.Wait(0)))))),
                List.of(new Stmt.Sync(1, List.of(new Stmt.Sync(0, List.of(new Stmt.Notify(0))))))));
    expect(p, false, 0, 0);
    expect(p, true, 2, 2);
  }

  /**
   * A waiting thread beside a lock attempt that notifies if it succeeds. The attempt succeeds
   * after the wait has unlocked the monitor, and the waiting thread finishes; it succeeds
   * before the block of the waiting thread, and the notification is lost; or it fails between
   * the lock and the wait of the other thread, and there is no notification.
   */
  @Test
  void lockAttemptBesideWait() {
    Program p =
        program(
            List.of(
                waiter(), List.of(new Stmt.Try(0, List.of(new Stmt.Notify(0)), List.of()))));
    expect(p, false, 1, 1);
    expect(p, true, 3, 3);
  }

  /**
   * A wait inside two blocks of its monitor gives two unlock events and two lock events; the
   * counts are those of {@link #oneWaiterOneNotification()}.
   */
  @Test
  void waitInsideTwoBlocks() {
    Program p =
        program(
            List.of(
                List.of(new Stmt.Sync(0, List.of(new Stmt.Sync(0, List.of(new Stmt.Wait(0)))))),
                List.of(new Stmt.Sync(0, List.of(new Stmt.Notify(0))))));
    expect(p, false, 1, 1);
    expect(p, true, 2, 2);
  }
}
