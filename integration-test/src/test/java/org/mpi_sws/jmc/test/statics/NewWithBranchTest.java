package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.INTERFACE_FIELD;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertAllInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.check;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * An object whose constructor arguments contain a branch. The class file then describes the stack
 * between {@code new} and the call of the constructor, and names the new object there by the
 * position of its {@code new}. The class that makes the object has to load, and the class of the
 * object has to be initialised at {@code new}: before the arguments are evaluated, and before the
 * constructor reads a static field.
 *
 * <p>The methods can share a JVM. Four of them need an initialiser that the JVM has not run yet;
 * each uses classes of its own for that, and can run only once in a JVM. The tests are skipped if
 * the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class NewWithBranchTest {

    /**
     * What each class finds, every method with {@code true} and then {@code false}.
     *
     * <ul>
     *   <li>conditional: 10 + 1 and 10 + 2;
     *   <li>nested: 10 + (100 + 1) and 10 + (100 + 2);
     *   <li>inLoop: the condition holds in the second round only, so 12 + 11 + 12; or in the
     *       other two, so 11 + 12 + 11;
     *   <li>inTry: 10 + 1; or the argument throws, and the handler gives 10 + 4;
     *   <li>numbered: the class of the object takes number 1 at {@code new}, then the argument
     *       takes 2, so 100 + 2; the second time the argument takes 3, so 100 - 3.
     * </ul>
     */
    private static final String RESULT = "11 12 111 112 35 34 11 14 102 97";

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inAnEnum(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, RESULT, NewWithBranchPrograms::inEnum);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inAClassWithFinalizer(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, RESULT, NewWithBranchPrograms::inFinalizerClass);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inAnIgnoredClass(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, RESULT, NewWithBranchPrograms::inIgnoredClass);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inAnInstrumentedClass(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, RESULT, NewWithBranchPrograms::inInstrumentedClass);
    }

    /**
     * Two threads make the first objects of a class. Under trust nothing orders its initialiser
     * before the use by the second thread, whose {@code new} is refused.
     */
    @Test
    void lateClassOfTwoThreadsIsRefusedUnderTrust() {
        assertRefused(
                "trust",
                NewWithBranchPrograms::twoThreadsMakeOne,
                NewWithBranchPrograms.X.class.getName()
                        + " is first used after a thread was started");
    }

    /** Under the other strategies one thread initialises the class: 10 + 1 and 10 + 2. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void lateClassOfTwoThreadsIsInitialisedOnce(String strategy) throws JmcCheckerException {
        assertAllInitial(
                23, observe(strategy, 10, NewWithBranchPrograms::twoThreadsMakeOne), strategy);
    }

    /**
     * An interface with a default method and a field whose initialiser throws. The JVM runs that
     * initialiser once, at the first {@code new} of a class that inherits the method; in Java
     * every execution catches the ExceptionInInitializerError. A second execution would get a
     * NoClassDefFoundError in its place. An instrumented class makes the object: the call before
     * {@code new} refuses the class, as each one with such an interface, before the JVM runs the
     * initialiser.
     */
    @Test
    void newOfAClassWhoseInterfaceFailsIsRefused() {
        assertRefused(
                "random",
                NewWithBranchPrograms::initialiserOfInterfaceFails,
                NewWithBranchPrograms.Throwing.class.getName() + INTERFACE_FIELD);
    }

    /** The same object with a plain argument, made by an enum: the call is before {@code new}. */
    @Test
    void newInAnEnumOfAClassWhoseInterfaceFailsIsRefused() {
        assertRefused(
                "random",
                NewWithBranchPrograms.MakesInheritsThrowing::plainArgument,
                NewWithBranchPrograms.Throwing.class.getName() + INTERFACE_FIELD);
    }

    /**
     * Pins a wrong result: made by an enum, with a branch in the argument. The frame at the branch
     * names the object by the position of {@code new}, so the call follows {@code new}, which
     * ends with an exception, so nothing is refused. Execution 1 catches the
     * ExceptionInInitializerError, as Java does in every execution. For execution 2 the class is
     * unusable in the JVM, and the program ends with a NoClassDefFoundError that it does not have
     * in Java. The checker passes on such an error of main as it is.
     */
    @Test
    void branchInAnEnumOfAClassWhoseInterfaceFailsEndsWithAnError() {
        List<Boolean> seen = new ArrayList<>();
        NoClassDefFoundError thrown =
                assertThrows(
                        NoClassDefFoundError.class,
                        () ->
                                check(
                                        "random",
                                        5,
                                        () ->
                                                seen.add(
                                                        NewWithBranchPrograms.MakesInheritsThrowing
                                                                .branchInArgument(true))));
        assertEquals(List.of(true), seen);
        String message = thrown.getMessage();
        assertTrue(
                message.contains(NewWithBranchPrograms.InheritsThrowing.class.getName()), message);
    }

    /**
     * The initialiser of a superclass sets a number to 5, and that of the subclass, which the JVM
     * runs, reads it. Java runs that of the superclass first, so the subclass reads 5. An
     * instrumented class makes the object: the call before {@code new} runs the initialiser of the
     * superclass, and then {@code new} that of the subclass. It keeps the 5 in later executions.
     */
    @Test
    void newInitialisesTheSuperclassFirst() throws JmcCheckerException {
        NewWithBranchPrograms.Memory.set(0);
        assertEquals(
                List.of(5, 5, 5),
                observe("random", 3, NewWithBranchPrograms::makesReadsMemory));
    }

    /** The same program in an enum, with a plain argument: the call is before {@code new}. */
    @Test
    void newInAnEnumInitialisesTheSuperclassFirst() throws JmcCheckerException {
        NewWithBranchPrograms.Memory.set(0);
        assertEquals(
                List.of(5, 5, 5),
                observe("random", 3, NewWithBranchPrograms.MakesReadsMemory::plainArgument));
    }

    /**
     * Pins a wrong result: in an enum, with a branch in the argument. The JVM runs the
     * initialiser of the subclass at {@code new}, where the number is 0; the call that follows
     * runs that of the superclass. The subclass keeps the 0 in later executions. Java gives 5 in
     * each.
     */
    @Test
    void branchInAnEnumInitialisesTheSuperclassLast() throws JmcCheckerException {
        NewWithBranchPrograms.Memory.set(0);
        assertEquals(
                List.of(0, 0, 0),
                observe(
                        "random",
                        3,
                        () -> NewWithBranchPrograms.MakesReadsMemory.branchInArgument(true)));
    }
}
