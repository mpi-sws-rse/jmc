package org.mpi_sws.jmcagentfixtures.outside;

import org.mpi_sws.jmcagentfixtures.excluded.ExcludedReader;
import org.mpi_sws.jmcoutside.ColorReader;
import org.mpi_sws.jmcoutside.CounterCaller;
import org.mpi_sws.jmcoutside.IgnoredTagReader;
import org.mpi_sws.jmcoutside.LimitReader;
import org.mpi_sws.jmcoutside.NameReader;
import org.mpi_sws.jmcoutside.TagLimitReader;
import org.mpi_sws.jmcoutside.TagReader;
import org.mpi_sws.jmcoutside.TaggedReader;

/** Programs inside the agent's packages that call classes outside them. */
public class Programs {

    private Programs() {}

    /** Correct: the outside class reads the value that the initializer sets. */
    public static void nameIsSet() {
        if (!"set".equals(NameReader.read())) {
            throw new AssertionError("the name is not set");
        }
    }

    /** Correct, as {@link #nameIsSet}; the reader is in another package. */
    public static void nameIsSetForTheOtherReader() {
        if (!"set".equals(ExcludedReader.read())) {
            throw new AssertionError("the name is not set");
        }
    }

    /** Fails in every execution: the limit that the outside class reads is one. */
    public static void limitIsNotOne() {
        if (LimitReader.read() == 1) {
            throw new AssertionError("the limit is one");
        }
    }

    /**
     * Correct: this class uses the field first, so that its initializer has run when the outside
     * class reads it.
     *
     * @param outside whether the outside class reads the field at all; if not, it is not loaded
     */
    public static void bothReadTheSame(boolean outside) {
        String mine = Names.NAME;
        if (!"set".equals(mine)) {
            throw new AssertionError("the name is not set");
        }
        if (outside && !mine.equals(NameReader.read())) {
            throw new AssertionError("the names differ");
        }
    }

    /** Correct: the outside class calls a static method, 11, and a constructor, 12. */
    public static void countsFromEleven() {
        if (CounterCaller.callBoth() != 1112) {
            throw new AssertionError("wrong numbers");
        }
    }

    /** Correct: the outside class adds the first element to the list of an interface. */
    public static void oneTag() {
        if (TagReader.add() != 1) {
            throw new AssertionError("not one tag");
        }
    }

    /** Correct, as {@link #oneTag}; the outside class names a class that inherits the list. */
    public static void oneTagThroughTheClass() {
        if (TaggedReader.add() != 1) {
            throw new AssertionError("not one tag");
        }
    }

    /** Correct: the outside class reads a constant, and a field of an interface left as it is. */
    public static void limitOfTags() {
        if (TagLimitReader.read() != 4 || !"set".equals(IgnoredTagReader.read())) {
            throw new AssertionError("wrong value");
        }
    }

    /** Correct: the outside class reads a constant of an enum. */
    public static void colorIsRed() {
        Color color = ColorReader.read();
        if (color != Color.RED || !"RED".equals(color.name())) {
            throw new AssertionError("wrong color");
        }
    }
}
