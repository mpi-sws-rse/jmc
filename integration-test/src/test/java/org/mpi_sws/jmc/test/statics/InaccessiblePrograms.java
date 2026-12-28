package org.mpi_sws.jmc.test.statics;

import org.mpi_sws.jmc.test.statics.far.IgnoredSub;
import org.mpi_sws.jmc.test.statics.far.Sub;
import org.mpi_sws.jmc.test.statics.far.SubWithStatic;
import org.mpi_sws.jmc.test.statics.hidden.Open;
import org.mpi_sws.jmc.test.statics.hidden.OpenWithInitialiser;

/**
 * Programs for {@link InaccessibleClassTest}, with superclasses that their subclasses or JMC
 * cannot access. This class has no static field.
 */
final class InaccessiblePrograms {

    private InaccessiblePrograms() {}

    /** An object with a field that two tasks use. */
    static final class Cell {
        int value;
    }

    /** Has a thread and main add one to a new object: several executions up to equivalence. */
    private static void race() {
        Cell cell = new Cell();
        Runnable add = () -> cell.value = cell.value + 1;
        Thread thread = new Thread(add);
        thread.start();
        add.run();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Returns the inherited static field after the first use of the subclass; changes it. */
    static int createsSub() {
        new Sub();
        int found = Open.get();
        Open.set(9);
        race();
        return found;
    }

    /** As {@link #createsSub}, for a subclass that is not to be instrumented. */
    static int createsIgnoredSub() {
        new IgnoredSub();
        int found = Open.get();
        Open.set(9);
        race();
        return found;
    }

    /** Returns the inherited static field and that of the subclass; changes both. */
    static String createsSubWithStatic() {
        new SubWithStatic();
        String found = OpenWithInitialiser.get() + " " + SubWithStatic.own;
        OpenWithInitialiser.set(9);
        SubWithStatic.own = 7;
        race();
        return found;
    }

    /** Looks up a class by its name, and returns whether the lookup gives that class. */
    static boolean looksUp(String name) {
        try {
            boolean found = Class.forName(name).getName().equals(name);
            race();
            return found;
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Extends a class of a module of the JDK, and has static state. */
    static final class ExtendsTool extends com.sun.tools.javac.Main {
        static int x = 5;
    }

    /** Returns the static field of the subclass, and changes it. */
    static int createsExtendsTool() {
        new ExtendsTool();
        int found = ExtendsTool.x;
        ExtendsTool.x = 9;
        race();
        return found;
    }
}
