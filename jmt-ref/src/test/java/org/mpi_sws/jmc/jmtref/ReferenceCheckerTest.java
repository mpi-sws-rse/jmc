package org.mpi_sws.jmc.jmtref;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * Programs whose verdicts are derived by hand from the definitions: load buffering with a value
 * that can and cannot justify itself, read batches, the dependence of validity on the
 * synchronization order, and compare-and-exchange.
 */
class ReferenceCheckerTest {

  private static final int OMEGA = 4;

  private static final String XY =
      "{ x = 0; y = 0; 0:X=x; 0:Y=y; 1:X=x; 1:Y=y; }\n";

  private static String verdict(String test, boolean single) {
    return Main.check(Litmus.parse(test), OMEGA, single, false).verdict();
  }

  private static void expect(String valid, String consistent, String test) {
    assertEquals(consistent, verdict(test, true), "consistent executions");
    assertEquals(valid, verdict(test, false), "valid executions");
  }

  private static String lbOdd(String condition) {
    return "Java lbodd\n" + XY
        + "Thread0 { int a = X.get(); int b = a | 1; Y.set(b); }\n"
        + "Thread1 { int c = Y.get(); X.set(c); }\n"
        + "exists (" + condition + ")";
  }

  @Test
  void loadBufferingWithOddValueOne() {
    expect("Sometimes", "Sometimes", lbOdd("0:a=1 /\\ 0:b=1 /\\ 1:c=1"));
  }

  @Test
  void loadBufferingWithOddValueFive() {
    expect("Never", "Sometimes", lbOdd("0:b=5"));
  }

  @Test
  void loadBufferingWithEvenValue() {
    expect("Never", "Never", lbOdd("0:b=2"));
  }

  @Test
  void constantWriteJustifiesTheCycle() {
    expect("Sometimes", "Sometimes",
        "Java const\n" + XY
            + "Thread0 { int a = X.get(); Y.set(1); }\n"
            + "Thread1 { int c = Y.get(); X.set(c); }\n"
            + "exists (0:a=1 /\\ 1:c=1)");
  }

  @Test
  void copiedValueDoesNotJustifyItself() {
    expect("Never", "Sometimes",
        "Java copy\n" + XY
            + "Thread0 { int a = X.get(); Y.set(a); }\n"
            + "Thread1 { int c = Y.get(); X.set(c); }\n"
            + "exists (0:a=1 /\\ 1:c=1)");
  }

  @Test
  void sameKeyInBothBranches() {
    expect("Sometimes", "Sometimes",
        "Java identity\n"
            + "{ x = 0; y = 0; z = 0; 0:X=x; 0:Y=y; 0:Z=z; 1:X=x; 1:Y=y; 1:Z=z; }\n"
            + "Thread0 { int a = X.get(); if (a == 1) { Z.set(2); Y.set(1); } else { Y.set(1); } }\n"
            + "Thread1 { int c = Y.get(); X.set(c); }\n"
            + "exists (0:a=1 /\\ 1:c=1)");
  }

  @Test
  void twoReadsCommittedInOneStage() {
    expect("Sometimes", "Sometimes",
        "Java batch\n" + XY
            + "Thread0 { int a = X.get(); int b = X.get(); if (a == b) { Y.set(1); } }\n"
            + "Thread1 { int c = Y.get(); if (c == 1) { X.set(1); } }\n"
            + "exists (0:a=1 /\\ 0:b=1 /\\ 1:c=1)");
  }

  private static String volatileCycle(String extraHandles, String extraThread, String condition) {
    return "Java volatile-cycle\n"
        + "{ x = 0; y = 0; v = 0;\n"
        + "0:X=x; 0:V=v; 1:V=v; 1:Y=y; 2:Y=y; 2:X=x; 3:V=v; " + extraHandles + "}\n"
        + "Thread0 { int a = X.get(); if (a == 1) { V.setVolatile(1); } }\n"
        + "Thread1 { int s = V.getVolatile(); Y.set(1); }\n"
        + "Thread2 { int t = Y.get(); X.set(t); }\n"
        + "Thread3 { V.setVolatile(2); }\n"
        + extraThread
        + "exists (" + condition + ")";
  }

  @Test
  void validWithOneSynchronizationOrder() {
    expect("Sometimes", "Sometimes", volatileCycle("", "", "0:a=1 /\\ 2:t=1 /\\ 1:s=2"));
  }

  @Test
  void invalidWhenTheSynchronizationOrderIsForced() {
    expect("Never", "Sometimes",
        volatileCycle(
            "4:V=v; ",
            "Thread4 { int p = V.getVolatile(); int q = V.getVolatile(); }\n",
            "0:a=1 /\\ 2:t=1 /\\ 1:s=2 /\\ 4:p=1 /\\ 4:q=2"));
  }

  @Test
  void storeBufferingOnPlainLocations() {
    expect("Sometimes", "Sometimes",
        "Java sb\n" + XY
            + "Thread0 { X.set(1); int a = Y.get(); }\n"
            + "Thread1 { Y.set(1); int b = X.get(); }\n"
            + "exists (0:a=0 /\\ 1:b=0)");
  }

  @Test
  void storeBufferingOnVolatileLocations() {
    expect("Never", "Never",
        "Java sb-volatile\n" + XY
            + "Thread0 { X.setVolatile(1); int a = Y.getVolatile(); }\n"
            + "Thread1 { Y.setVolatile(1); int b = X.getVolatile(); }\n"
            + "exists (0:a=0 /\\ 1:b=0)");
  }

  @Test
  void updateReadingTheInitialValueSucceeds() {
    expect("Sometimes", "Sometimes",
        "Java cax-init\n{ x = 0; 0:X=x; 1:X=x; }\n"
            + "Thread0 { int r = X.compareAndExchange(0, 1); }\n"
            + "Thread1 { int q = X.getVolatile(); }\n"
            + "exists (0:r=0 /\\ 1:q=1)");
  }

  @Test
  void updateReadingAnEarlierWriteOfItsThreadSucceeds() {
    expect("Sometimes", "Sometimes",
        "Java cax-own\n{ x = 0; 0:X=x; 1:X=x; }\n"
            + "Thread0 { X.setVolatile(1); int r = X.compareAndExchange(1, 2); }\n"
            + "Thread1 { int q = X.getVolatile(); }\n"
            + "exists (0:r=1 /\\ 1:q=2)");
  }

  @Test
  void twoUpdatesOfTheSameValueExcludeEachOther() {
    expect("Never", "Never",
        "Java cax-atomic\n{ x = 0; 0:X=x; 1:X=x; }\n"
            + "Thread0 { int r = X.compareAndExchange(0, 1); }\n"
            + "Thread1 { int s = X.compareAndExchange(0, 2); }\n"
            + "exists (0:r=0 /\\ 1:s=0)");
  }

  @Test
  void failedUpdateIsARead() {
    expect("Sometimes", "Sometimes",
        "Java cax-fail\n{ x = 0; 0:X=x; 1:X=x; }\n"
            + "Thread0 { int r = X.compareAndExchange(0, 1); }\n"
            + "Thread1 { int s = X.compareAndExchange(0, 2); }\n"
            + "exists (0:r=2 /\\ 1:s=0)");
  }

  @Test
  void arithmeticIsModular() {
    expect("Sometimes", "Sometimes",
        "Java wrap\n{ x = 0; 0:X=x; }\n"
            + "Thread0 { int a = 7 + 1; X.set(a); int b = X.get(); }\n"
            + "exists (0:b < 0)");
  }

  @Test
  void mixedAccessModesAreRejected() {
    assertThrows(
        UnsupportedOperationException.class,
        () -> Litmus.parse(
            "Java mixed\n{ x = 0; 0:X=x; }\nThread0 { X.set(1); int a = X.getVolatile(); }\n"
                + "exists (0:a=1)"));
  }
}
