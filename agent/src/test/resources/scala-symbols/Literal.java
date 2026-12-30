package com.example;

import scala.Symbol;

/**
 * The literal {@code Symbol("name")}. The Java compiler cannot make the instruction to which the Scala
 * compiler translates it, so the test puts a class file with that instruction in place of this one.
 */
public final class Literal {
    private Literal() {}

    public static Symbol symbol() {
        throw new IllegalStateException("the test has not replaced this class");
    }
}
