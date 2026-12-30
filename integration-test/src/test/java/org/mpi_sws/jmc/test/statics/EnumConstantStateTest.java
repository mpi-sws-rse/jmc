package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Fields of enum constants, whether or not the agent manages static initialisation. The JVM makes
 * a constant once, and JMC does not set its fields again, so an execution finds what earlier ones
 * have left there. The first access of a check to such a field that can change is recorded, the
 * program goes on, and the check ends as not supported after that execution, the first one here.
 * The declaration decides, not what the program does with the field.
 *
 * <p>The methods can share a JVM: each has an enum of its own.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class EnumConstantStateTest {

    private static final String NOT_FINAL = "it is not final";

    /** The reason for a final field of a type that is not one of the known values. */
    private static String changeable(Class<?> type) {
        return "its type " + type.getName() + " can be changed";
    }

    /** Asserts that a check is refused in its first execution, for the field of the enum. */
    private static void refused(
            String strategy, String type, String field, String why, Supplier<?> program) {
        assertEquals(
                "not supported: enum "
                        + type
                        + " has the field "
                        + field
                        + " that can change ("
                        + why
                        + "): an enum constant is not created again in every execution, so a"
                        + " change in one execution is seen by the next",
                refusalIn(1, strategy, List.of(), program));
    }

    /** Unrefused, the second execution would find 2 and Java gives 1. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void writeOfAFieldThatIsNotFinal(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.Written.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::writes);
    }

    /** Pins that a correct program is refused: it only reads the field, 0 in every execution. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readOfAFieldThatIsNotFinal(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.OnlyRead.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::reads);
    }

    /** Unrefused, the second execution would find two elements. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void changeOfAListInAFinalField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithList.class.getName(),
                "list",
                changeable(List.class),
                EnumConstantStatePrograms::addsToList);
    }

    /**
     * Pins that a correct program is refused: it only reads the list, which cannot be changed. The
     * type of the field is List, and the object in it is not looked at.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readOfAListInAFinalField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithFixedList.class.getName(),
                "list",
                changeable(List.class),
                EnumConstantStatePrograms::readsList);
    }

    /** Pins that a correct program is refused: the function in the final field has no state. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void functionInAFinalField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithFunction.class.getName(),
                "function",
                changeable(java.util.function.IntBinaryOperator.class),
                EnumConstantStatePrograms::callsFunction);
    }

    /**
     * The program is instrumented and looks for a field of JMC's counter, which the enum does not
     * have. The access is recorded before that, so the refusal is reported and not the error.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void counterInAFinalField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCounter.class.getName(),
                "counter",
                changeable(java.util.concurrent.atomic.AtomicInteger.class),
                EnumConstantStatePrograms::counts);
    }

    /** An int, a String, an Integer and a constant without a field: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void finalFieldsWithValues(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "5a7X", EnumConstantStatePrograms::readsValues);
    }

    /** The program names no field; the method of the enum has the access. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void accessInAMethodOfTheEnum(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.OwnMethod.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::callsOwnMethod);
    }

    /** The class of the constant declares the field, so the message names that class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldOfAConstantWithABody(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.FieldInBody.class.getName() + "$1",
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::callsBodyWithField);
    }

    /** The access names the class of the constant; the message names the enum. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldThatAConstantWithABodyInherits(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.FieldInherited.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::callsBodyThatInherits);
    }

    /**
     * The enum has fields that can change, and the constructor sets them. The program uses only
     * the name of the constant, so nothing is recorded, also not when the JVM makes it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldsThatTheCheckDoesNotUse(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "ONE", EnumConstantStatePrograms::usesOnlyTheName);
    }

    /**
     * Before a check the field goes from 0 to 1, and nothing is refused. A check that does not use
     * the field passes. One that reads it finds the 1, which no execution resets, and is refused.
     */
    @Test
    void accessBeforeTheCheck() throws JmcCheckerException {
        assertEquals(1, EnumConstantStatePrograms.setsBefore());
        assertEquals(
                List.of("ONE", "ONE", "ONE"),
                observe("random", 3, EnumConstantStatePrograms::usesNameOfSetBefore));
        List<Integer> seen = new ArrayList<>();
        refused(
                "random",
                EnumConstantStatePrograms.SetBefore.class.getName(),
                "n",
                NOT_FINAL,
                () -> seen.add(EnumConstantStatePrograms.readsSetBefore()));
        assertEquals(List.of(1), seen);
    }

    /** The access is in a thread that the program starts. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void accessInAnotherThread(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.InThread.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::writesInThread);
    }

    /** The program calls a method of an interface. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void accessThroughAnInterface(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.ByInterface.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::callsThroughInterface);
    }

    /** Asserts that three executions pass which use only the name of the constant. */
    private static void nameIsUsable(Supplier<String> program) throws JmcCheckerException {
        assertEquals(List.of("ONE", "ONE", "ONE"), observe("random", 3, program));
    }

    /**
     * The JVM makes the constant inside the first check, once, and the method that the constructor
     * calls sets the field to 5 then. That is no use by an execution, so the check passes. A later
     * check that reads the field itself finds 5, as in Java, and is refused by the declaration.
     */
    @Test
    void methodCalledByTheConstructor() throws JmcCheckerException {
        nameIsUsable(EnumConstantStatePrograms::usesNameOfConstructed);
        List<Integer> seen = new ArrayList<>();
        refused(
                "random",
                EnumConstantStatePrograms.SetByConstructorsMethod.class.getName(),
                "n",
                NOT_FINAL,
                () -> seen.add(EnumConstantStatePrograms.readsConstructed()));
        assertEquals(List.of(5), seen);
    }

    /** As the test before, with lambdas: the constructor's sets 5, the initialiser's adds 1. */
    @Test
    void lambdasRunByTheInitialiser() throws JmcCheckerException {
        nameIsUsable(EnumConstantStatePrograms::usesNameOfSetByLambdas);
        List<Integer> seen = new ArrayList<>();
        refused(
                "random",
                EnumConstantStatePrograms.SetByLambdas.class.getName(),
                "n",
                NOT_FINAL,
                () -> seen.add(EnumConstantStatePrograms.readsSetByLambdas()));
        assertEquals(List.of(6), seen);
    }

    /**
     * The initialiser of the first enum sets a field and then throws. The program catches the error
     * and changes the second enum on the same thread. The first one has ended then, so the
     * check is refused, for the second one.
     */
    @Test
    void initialiserThatThrows() {
        refused(
                "random",
                EnumConstantStatePrograms.AfterFailure.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::writesAfterAFailure);
    }

    /**
     * Pins a limit: a correct program is refused, once in a JVM. The enum declares no field, so
     * its initialiser is not told apart, and what the constructor does to the field of the
     * constant's own class counts as a use. In a later check the constant exists.
     */
    @Test
    void constructorSetsAFieldOfTheConstantsClass() throws JmcCheckerException {
        refused(
                "random",
                EnumConstantStatePrograms.BodySetByConstructor.class.getName() + "$1",
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::usesNameOfBodySetByConstructor);
        nameIsUsable(EnumConstantStatePrograms::usesNameOfBodySetByConstructor);
    }

    /**
     * Pins a limit: a correct program is refused, once in a JVM. Only the thread that runs the
     * initialiser is left out, and the constructor has another one set the field.
     */
    @Test
    void anotherThreadSetsTheFieldForTheConstructor() throws JmcCheckerException {
        refused(
                "random",
                EnumConstantStatePrograms.SetByOtherThread.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::usesNameOfSetByOtherThread);
        nameIsUsable(EnumConstantStatePrograms::usesNameOfSetByOtherThread);
    }

    /**
     * Pins a wrong result, a documented limit: state in a static map of the enum is not seen. Java
     * gives 1 in every execution.
     */
    @Test
    void stateInAStaticMapIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 2, 3),
                observe("random", 3, EnumConstantStatePrograms::countsInStaticMap));
    }

    /** Pins the same for an access in a class that the agent leaves out. Java gives 1. */
    @Test
    void accessInAnIgnoredClassIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 2, 3),
                observe("random", 3, EnumConstantStatePrograms::writesInIgnoredClass));
    }

    /** Pins the same for reflection. Java gives 1. */
    @Test
    void accessByReflectionIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 2, 3),
                observe("random", 3, EnumConstantStatePrograms::writesByReflection));
    }

    /** An enum of the test itself, which carries no annotation. */
    enum Nested {
        ONE;

        int n;

        int next() {
            return ++n;
        }
    }

    /** The annotation of the test class does not hold for the enum inside it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumInsideTheTestClass(String strategy) {
        refused(strategy, Nested.class.getName(), "n", NOT_FINAL, Nested.ONE::next);
    }
}
