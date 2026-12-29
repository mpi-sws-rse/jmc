package org.mpi_sws.jmc.mp.obligation;

/**
 * The code of a process in state-machine form. The process is in a declared state, performs the operation of the state,
 * and computes the next state from the state and the answer; nothing else influences it.
 *
 * <p><b>Assumptions, checked only in part.</b> Both methods are deterministic, terminate, and use nothing but their
 * arguments and constants: no field that changes, no random value, no clock, no thread, no reflection. They raise no
 * event besides the conditions of {@link org.mpi_sws.jmc.api.mp.Symbolic}. Data are compared only through these
 * conditions: {@code equals}, {@code hashCode} and the text of a state, value or term, and what else shows the
 * structure of a term, are refused, and so is every member of JMC but the constructors and accessors of states, values
 * and operations, the arithmetic and comparisons of terms, {@code Symbolic.eval} and {@code check}, and {@code
 * JmcAssert.check}. So instead of {@code s.equals(State.of("p", SymInt.of(0)))} write {@code s.control().equals("p") &&
 * Symbolic.eval(s.get(0).eq(0))}. Where the static type does not show it, as in {@code List.contains}, it is not
 * refused, and a program that branches on it can be proved wrongly. Objects are not compared by {@code ==} and {@code
 * !=} except enums; for the special values there are {@link State#isError} and {@link Value#isBottom}. A term is
 * multiplied by a number, {@code times(2)}, not by a term. The integers of the check are unbounded; those of a run are
 * not (an {@link ArithmeticException} at about 2^31 bits), and as for stack and memory this limit is not checked. For
 * each control point there are finitely many paths of conditions; a loop on a symbolic condition is not allowed.
 *
 * <p><b>Constants under the agent.</b> A static field of a class that the agent rewrites is refused, also a final one
 * and the one behind a {@code switch} on an enum, unless the compiler copies its value. Give such values to the state
 * machine through its constructor, or declare them in a class with {@link
 * org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation}: there a final field is accepted if its type is primitive, a
 * boxed type, String, an enum without mutable fields, or an immutable type of this package.
 *
 * <p>With and without the agent, a final static field is a constant only if its value does not depend on which class is
 * used first. Classes whose static initialisers depend on each other are refused.
 */
public interface StateMachine {

    /**
     * The operation of a state. The control point alone determines its kind, the destination and the kind of a message,
     * the kinds a receive accepts, and the choice set; the data of a message are terms in the data of the state. Not
     * asked in {@link State#ERR}.
     *
     * @param state the state
     * @return the operation
     */
    Operation operation(State state);

    /**
     * The next state. It may ask symbolic conditions. An {@link AssertionError}, as of {@code Symbolic.check}, means
     * {@link State#ERR}. A failed assume must be a state with the operation {@code stop}.
     *
     * @param state the state in which the operation was performed
     * @param answer the answer of the operation
     * @return the next state
     */
    State next(State state, Value answer);
}
