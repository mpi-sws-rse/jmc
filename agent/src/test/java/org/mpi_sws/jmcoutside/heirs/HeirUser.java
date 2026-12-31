package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Argued;
import org.mpi_sws.jmcagentfixtures.heirs.FinalizerBelowBase;
import org.mpi_sws.jmcagentfixtures.heirs.IgnoredBelowBase;
import org.mpi_sws.jmcagentfixtures.heirs.InsideHeir;
import org.mpi_sws.jmcagentfixtures.heirs.Written;

import java.util.function.IntSupplier;

/** Library code that is not instrumented and uses each class for the first time. */
public class HeirUser {

    private HeirUser() {}

    /**
     * Reads the static field of {@link Heir}.
     *
     * @return one
     */
    public static int readField() {
        return Heir.own;
    }

    /**
     * Calls the static method of {@link Heir}.
     *
     * @return one
     */
    public static int callMethod() {
        return Heir.own();
    }

    /**
     * Makes a {@link Heir}.
     *
     * @return one
     */
    public static int create() {
        return new Heir().ownOfObject();
    }

    /**
     * Calls the static method of {@link Heir} through a method reference.
     *
     * @return one
     */
    public static int callReference() {
        IntSupplier own = Heir::own;
        return own.getAsInt();
    }

    /**
     * Makes a {@link PlainHeir}.
     *
     * @return six
     */
    public static int createPlain() {
        return new PlainHeir().sixOfObject();
    }

    /**
     * Calls the static method of {@link PlainHeir}.
     *
     * @return six
     */
    public static int callPlain() {
        return PlainHeir.six();
    }

    /**
     * Makes an {@link EagerHeir}.
     *
     * @return one
     */
    public static int createEager() {
        return new EagerHeir().read();
    }

    /**
     * Makes a {@link ConstantHeir}.
     *
     * @return six
     */
    public static int createConstant() {
        return new ConstantHeir().six();
    }

    /**
     * Uses the subclass inside the packages, and reads a field of an interface.
     *
     * @return six
     */
    public static int readNumbers() {
        InsideHeir.own();
        return Numbers.SIX[0];
    }

    /**
     * Uses the subclass inside the packages, and an enum.
     *
     * @return six
     */
    public static int useShade() {
        InsideHeir.own();
        return Shade.DARK.number();
    }

    /**
     * Calls the static method of the subclass inside the packages.
     *
     * @return one
     */
    public static int callInside() {
        return InsideHeir.own();
    }

    /**
     * Calls the static method of {@link LowHeir}.
     *
     * @return one
     */
    public static int callLow() {
        return LowHeir.own();
    }

    /**
     * Calls the static method of {@link LowPlain}.
     *
     * @return one
     */
    public static int callLowPlain() {
        return LowPlain.ownOfMiddle();
    }

    /**
     * Reads the counter of {@link StatelessHeir}.
     *
     * @return three
     */
    public static int readCount() {
        return StatelessHeir.count();
    }

    /**
     * Increments the counter of {@link StatelessHeir}.
     *
     * @return four at the first call of an execution
     */
    public static int countOn() {
        return StatelessHeir.countOn();
    }

    /**
     * Calls the static method of {@link WritingHeir}.
     *
     * @return three
     */
    public static int callWriting() {
        return WritingHeir.own();
    }

    /**
     * Calls the static method of {@link FinalizerHeir}.
     *
     * @return six
     */
    public static int callFinalizerHeir() {
        return FinalizerHeir.sixOfSuper();
    }

    /**
     * Calls the static method of {@link LowFinalizerHeir}.
     *
     * @return six
     */
    public static int callLowFinalizerHeir() {
        return LowFinalizerHeir.sixOfSuper();
    }

    /**
     * Calls the static method of {@link IgnoredHeir}.
     *
     * @return six
     */
    public static int callIgnoredHeir() {
        return IgnoredHeir.sixOfSuper();
    }

    /**
     * Calls the static method of {@link LowIgnoredHeir}.
     *
     * @return six
     */
    public static int callLowIgnoredHeir() {
        return LowIgnoredHeir.sixOfSuper();
    }

    /**
     * Makes an {@link Argued}, whose initializer writes what the argument reads.
     *
     * @return one
     */
    public static int createArgued() {
        return new Argued(Written.get()).number();
    }

    /**
     * Reads the static field of {@link FinalizerBelowBase}.
     *
     * @return six
     */
    public static int readFinalizerField() {
        return FinalizerBelowBase.six;
    }

    /**
     * Reads the static field of {@link IgnoredBelowBase}.
     *
     * @return six
     */
    public static int readIgnoredField() {
        return IgnoredBelowBase.six;
    }
}
