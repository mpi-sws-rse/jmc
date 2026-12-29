package com.example;

import scala.Symbol;
import scala.Symbol$;

/**
 * The programs of the test, each a class of its own. They are right: two symbols with one name are one
 * object. Each execution prints the identity of the literal's object.
 */
public final class Programs {

    static final class Shared {
        Symbol literal;
        Symbol byName;
        int count;

        synchronized void add() {
            count++;
        }
    }

    /** Not a constant, so the name is another String than that of the literal. */
    private static Symbol byName() {
        return Symbol$.MODULE$.apply(new String("name"));
    }

    private static void check(Symbol literal, Symbol byName) {
        System.out.println("LITERAL=" + System.identityHashCode(literal));
        if (literal != byName) {
            throw new AssertionError("expected 1 symbol, found 2");
        }
    }

    private static void together(Runnable first, Runnable second) {
        Thread one = new Thread(first);
        Thread two = new Thread(second);
        one.start();
        two.start();
        try {
            one.join();
            two.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One thread uses the literal, the other makes the symbol by its name. */
    public static final class TwoThreads implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            together(
                    () -> shared.literal = Literal.symbol(),
                    () -> shared.byName = byName());
            check(shared.literal, shared.byName);
        }
    }

    /** The threads take a lock in two orders, so trust has two executions; then one thread compares. */
    public static final class AfterTwoThreads implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            together(shared::add, shared::add);
            check(Literal.symbol(), byName());
        }
    }

    /** One thread uses the literal first; all executions of trust repeat this part. */
    public static final class BeforeTwoThreads implements Runnable {
        @Override
        public void run() {
            Symbol literal = Literal.symbol();
            Shared shared = new Shared();
            together(shared::add, shared::add);
            check(literal, byName());
        }
    }
}
