package com.example;

import scala.Console$;
import scala.Predef$;

/**
 * The programs of the test, each a class of its own. The constructor runs before the check, as a set-up
 * does; {@code run} is the program.
 */
public final class Programs {

    private static void print(String line) {
        Predef$.MODULE$.println(line);
    }

    public static final class PrintsInBoth implements Runnable {
        public PrintsInBoth() {
            print("SET_UP=printed");
        }

        @Override
        public void run() {
            print("PROGRAM=printed");
        }
    }

    /** The program uses the console, but not a field with an object that can change. */
    public static final class PrintsInTheSetUp implements Runnable {
        public PrintsInTheSetUp() {
            print("SET_UP=printed");
        }

        @Override
        public void run() {
            if (Console$.MODULE$ == null) {
                throw new AssertionError("expected 1 console, found 0");
            }
        }
    }

    public static final class PrintsInTheProgram implements Runnable {
        @Override
        public void run() {
            print("PROGRAM=printed");
        }
    }
}
