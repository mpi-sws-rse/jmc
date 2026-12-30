package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assumeManagedStatics;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assumeNoManagedStatics;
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
import org.mpi_sws.jmc.uninstrumented.LibraryMode;

/**
 * Fields of enum constants, whether or not the agent manages static initialisation. The JVM makes
 * a constant once, and JMC does not set its fields again, so an execution finds what earlier ones
 * have left there. The first access of a check to such a field that can change is recorded, the
 * program goes on, and the check ends as not supported after that execution, the first one here.
 * For a field that is not final the declaration decides, for a final one the object in it; not
 * what the program does with it. The static fields of an enum, whose static initialiser runs once,
 * are judged in the same way.
 *
 * <p>The methods can share a JVM: each has an enum of its own, or a field that no other one uses.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class EnumConstantStateTest {

    private static final String NOT_FINAL = "it is not final";

    /** The reason for a final field that holds an object of the class. */
    private static String holds(String className) {
        return "it holds an object of class " + className + ", which can change";
    }

    /** The reason for a final field that holds a lambda made in the class. */
    private static String holdsLambdaOf(Class<?> type) {
        return "it holds a lambda of class " + type.getName() + ", which can change";
    }

    /** The reason for a final field of a type for concurrency, whatever it holds. */
    private static String ofType(String typeName) {
        return "its type " + typeName + " can be changed";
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

    /** As {@link #refused}, for a static field of the enum. */
    private static void refusedStatic(
            String strategy, String type, String field, String why, Supplier<?> program) {
        assertEquals(
                "not supported: enum "
                        + type
                        + " has the static field "
                        + field
                        + " that can change ("
                        + why
                        + "): a static field of an enum is not set again in every execution, so a"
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
                holds("java.util.ArrayList"),
                EnumConstantStatePrograms::addsToList);
    }

    /** The list cannot be changed and holds texts: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readOfAListInAFinalField(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 2, EnumConstantStatePrograms::readsList);
    }

    /** A lambda that uses no variable from around it has no field: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void functionInAFinalField(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 5, EnumConstantStatePrograms::callsFunction);
    }

    /** A captured variable is a field of the lambda. Pins that this correct program is refused. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void functionWithACapturedVariable(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCapture.class.getName(),
                "function",
                holdsLambdaOf(EnumConstantStatePrograms.WithCapture.class),
                EnumConstantStatePrograms::callsCapturingFunction);
    }

    /** The receiver is captured, here a text. Pins that this correct program is refused. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void referenceWithItsReceiver(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithReferences.class.getName(),
                "bound",
                holdsLambdaOf(EnumConstantStatePrograms.WithReferences.class),
                EnumConstantStatePrograms::callsBoundReference);
    }

    /** A reference to a static method captures nothing: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void referenceWithoutAReceiver(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 3, EnumConstantStatePrograms::callsFreeReference);
    }

    /** Pins that a correct program is refused: every array counts as state. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void tableThatIsOnlyRead(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithTable.class.getName(),
                "table",
                holds("int[]"),
                EnumConstantStatePrograms::readsTable);
    }

    /** Unrefused, the second execution would give 2. The enum has the access itself. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void arrayThatAMethodChanges(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCell.class.getName(),
                "cell",
                holds("int[]"),
                EnumConstantStatePrograms::countsInCell);
    }

    /** Unrefused, the second execution would give 2. The message names the outer list. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void listOfAListThatChanges(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCollections.class.getName(),
                "ofChangeable",
                holds("java.util.ImmutableCollections$List12"),
                EnumConstantStatePrograms::changesElementOfList);
    }

    /** Pins that a correct program is refused: what is behind the view is not looked at. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void viewOfAList(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCollections.class.getName(),
                "view",
                holds(
                        "java.util.Collections$UnmodifiableRandomAccessList"),
                EnumConstantStatePrograms::readsView);
    }

    /** Pins that a correct program is refused: the list could be changed. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void arrayListThatIsOnlyRead(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCollections.class.getName(),
                "onlyRead",
                holds("java.util.ArrayList"),
                EnumConstantStatePrograms::readsArrayList);
    }

    /** A map that cannot be changed, of texts: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void mapOfTexts(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "b", EnumConstantStatePrograms::readsMap);
    }

    /** A text, two numbers, an enum constant and a list of a text: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void listOfValues(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 5, EnumConstantStatePrograms::readsListOfValues);
    }

    /** Unrefused, the second execution would give 2. The entry can be changed, the list not. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void listOfAnEntryThatChanges(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithParts.class.getName(),
                "entries",
                holds("java.util.ImmutableCollections$List12"),
                EnumConstantStatePrograms::changesEntryOfList);
    }

    /** Pins that a correct program is refused: only the entries of a map are looked into. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void listOfAnEntryThatCannotChange(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithParts.class.getName(),
                "fixedEntries",
                holds("java.util.ImmutableCollections$List12"),
                EnumConstantStatePrograms::readsFixedEntry);
    }

    /** A map that cannot be changed, of a text and a number: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void mapOfANumber(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 1, EnumConstantStatePrograms::readsNumberInMap);
    }

    /** Unrefused, the second execution would give "b": the iterator has a position. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void iteratorOfAFixedList(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithParts.class.getName(),
                "iterator",
                holds("java.util.ImmutableCollections$ListItr"),
                EnumConstantStatePrograms::movesIterator);
    }

    /** Pins that a correct program is refused: the type decides, also for a reference. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void factoryOfThreads(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithParts.class.getName(),
                "factory",
                ofType("java.util.concurrent.ThreadFactory"),
                EnumConstantStatePrograms::readsFactory);
    }

    /** Declared as Object, the field holds a text: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void textDeclaredAsObject(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "a", EnumConstantStatePrograms::readsText);
    }

    /** Declared as Object, the field holds a counter. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void counterDeclaredAsObject(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithObjects.class.getName(),
                "counter",
                holds("java.util.concurrent.atomic.AtomicInteger"),
                EnumConstantStatePrograms::readsCounterAsObject);
    }

    /** Declared as Number, the field holds a BigDecimal: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void decimalDeclaredAsNumber(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 5, EnumConstantStatePrograms::readsNumber);
    }

    /** Declared as BigDecimal, the field holds one: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void decimalInAFinalField(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, 6, EnumConstantStatePrograms::readsDecimal);
    }

    /** Declared as BigDecimal, it holds a subclass with state: unrefused, 2 would follow. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void subclassOfADecimal(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithObjects.class.getName(),
                "counted",
                holds(EnumConstantStatePrograms.Counted.class.getName()),
                EnumConstantStatePrograms::usesCountedNumber);
    }

    /** No object, no state: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void finalFieldWithoutAnObject(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, true, EnumConstantStatePrograms::readsNothing);
    }

    /** Pins that a correct program is refused: that the fields are final is not looked at. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void objectOfTheProgram(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithObjects.class.getName(),
                "point",
                holds(EnumConstantStatePrograms.Point.class.getName()),
                EnumConstantStatePrograms::readsPoint);
    }

    /** Pins the same for a record. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void recordOfTheProgram(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithObjects.class.getName(),
                "pair",
                holds(EnumConstantStatePrograms.Pair.class.getName()),
                EnumConstantStatePrograms::readsPair);
    }

    /** The enum has the access itself; the declared type decides. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void counterUsedInTheEnum(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithOwnCounter.class.getName(),
                "counter",
                ofType("java.util.concurrent.atomic.AtomicInteger"),
                EnumConstantStatePrograms::countsInOwnMethod);
    }

    /**
     * The program is instrumented and looks for a field of JMC's counter, which the enum does not
     * have, so the read ends with a NoSuchFieldError. The refusal is recorded before the read.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void counterInAFinalField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCounter.class.getName(),
                "counter",
                ofType("java.util.concurrent.atomic.AtomicInteger"),
                EnumConstantStatePrograms::counts);
    }

    /** The same for an array of counters, whose type the agent replaces as well. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void arrayOfCountersInAFinalField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCounters.class.getName(),
                "counters",
                ofType("java.util.concurrent.atomic.AtomicInteger[]"),
                EnumConstantStatePrograms::countsInArray);
    }

    /**
     * Has state that only its own methods use. It is public for {@code StepCaller}, a class
     * outside the instrumented packages.
     */
    public enum CalledFromOutside {
        ONE;

        private int n;
        private final int[] cell = {0};

        public int next() {
            return ++n;
        }

        public int nextInCell() {
            return ++cell[0];
        }
    }

    /** Only a class outside the instrumented packages calls the method, which has the access. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void methodCalledFromOutsideThePackages(String strategy) {
        refused(
                strategy,
                CalledFromOutside.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::countsFromOutside);
    }

    /** As before, for an array in a final field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void methodWithAFinalFieldCalledFromOutside(String strategy) {
        refused(
                strategy,
                CalledFromOutside.class.getName(),
                "cell",
                holds("int[]"),
                EnumConstantStatePrograms::countsInCellFromOutside);
    }

    /** Only a class that the agent leaves out by its annotation calls the method. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void methodCalledFromAnIgnoredClass(String strategy) {
        refused(
                strategy,
                CalledFromOutside.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::countsFromIgnoredClass);
    }

    /** As before, for an array in a final field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void methodWithAFinalFieldCalledFromAnIgnoredClass(String strategy) {
        refused(
                strategy,
                CalledFromOutside.class.getName(),
                "cell",
                holds("int[]"),
                EnumConstantStatePrograms::countsInCellFromIgnoredClass);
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
     * The enum declares no field; the class of its constant does, and a method that the constructor
     * calls sets it. That is part of the initialiser of the enum, so the check passes. A later
     * check that calls the method itself is refused.
     */
    @Test
    void constructorSetsAFieldOfTheConstantsClass() throws JmcCheckerException {
        nameIsUsable(EnumConstantStatePrograms::usesNameOfBodySetByConstructor);
        refused(
                "random",
                EnumConstantStatePrograms.BodySetByConstructor.class.getName() + "$1",
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::setsFieldOfBody);
    }

    /**
     * An enum without a field reads one of another enum in a method that its constructor calls. The
     * JVM does that once, so the check passes. A later check that reads the field is refused.
     */
    @Test
    void constructorUsesTheStateOfAnotherEnum() throws JmcCheckerException {
        nameIsUsable(EnumConstantStatePrograms::usesNameOfReader);
        List<Integer> seen = new ArrayList<>();
        refused(
                "random",
                EnumConstantStatePrograms.ReadByConstructor.class.getName(),
                "n",
                NOT_FINAL,
                () -> seen.add(EnumConstantStatePrograms.readsReadByConstructor()));
        assertEquals(List.of(3), seen);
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
     * Unrefused, the second execution would give 2: the static map keeps what the first one put.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void stateInAStaticMap(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithStaticMap.class.getName(),
                "COUNTS",
                holds("java.util.HashMap"),
                EnumConstantStatePrograms::countsInStaticMap);
    }

    /**
     * Pins that a correct program is refused: no execution changes the map, but it could be
     * changed.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void indexThatIsOnlyRead(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithIndex.class.getName(),
                "BY_TEXT",
                holds("java.util.HashMap"),
                EnumConstantStatePrograms::findsByText);
    }

    /**
     * Pins that a correct program is refused: every array counts as state, also one of constants.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void arrayOfTheConstants(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithAll.class.getName(),
                "ALL",
                holds(EnumConstantStatePrograms.WithAll.class.getName() + "[]"),
                EnumConstantStatePrograms::readsArrayOfConstants);
    }

    /** The list cannot be changed and holds constants: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void listOfTheConstants(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, "B", EnumConstantStatePrograms::readsListOfConstants);
    }

    /** Two values, a constant of the compiler and a constant of the enum: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void staticFinalFieldsWithValues(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy, "567ONE", EnumConstantStatePrograms::readsStaticValues);
    }

    /** Unrefused, the second execution would give 2. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void staticFieldThatIsNotFinal(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithStaticCount.class.getName(),
                "count",
                NOT_FINAL,
                EnumConstantStatePrograms::countsInStaticField);
    }

    /** Pins that a correct program is refused: another class only reads the field, always 3. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void staticFieldReadInAnotherClass(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithStaticCount.class.getName(),
                "start",
                NOT_FINAL,
                EnumConstantStatePrograms::readsStaticField);
    }

    /** Unrefused, the second execution would give 2. The type decides. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void staticCounterUsedInTheEnum(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithStaticCounter.class.getName(),
                "NEXT",
                ofType("java.util.concurrent.atomic.AtomicInteger"),
                EnumConstantStatePrograms::countsInStaticCounter);
    }

    /**
     * The class that reads the field names JMC's counter as its type, and the enum has no such
     * field: the read fails. The refusal is recorded before it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void staticCounterUsedInAnotherClass(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithStaticCounter.class.getName(),
                "NEXT",
                ofType("java.util.concurrent.atomic.AtomicInteger"),
                EnumConstantStatePrograms::countsInStaticCounterItself);
    }

    /**
     * The declared type decides, before the read. JMC's vector is a subclass of the JDK's, so the
     * read names the type of the field and works. The vector is the JDK's own, since the enum makes
     * it; the call on it is refused as well, but only the first refusal is reported.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void vectorOfAConstantUsedInAnotherClass(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithVector.class.getName(),
                "v",
                ofType("java.util.Vector"),
                EnumConstantStatePrograms::addsToVector);
    }

    /** As {@link #vectorOfAConstantUsedInAnotherClass}, for a stack in a static field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void staticStackUsedInAnotherClass(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithStaticStack.class.getName(),
                "S",
                ofType("java.util.Stack"),
                EnumConstantStatePrograms::pushesOnStaticStack);
    }

    /**
     * The declared type is a list, so the object decides, after the read. The agent does not
     * replace what an enum creates: the object is the JDK's vector and not JMC's.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void vectorInAFieldDeclaredAsAList(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithVectorAsList.class.getName(),
                "names",
                holds("java.util.Vector"),
                EnumConstantStatePrograms::addsToVectorAsList);
    }

    /** As {@link #vectorInAFieldDeclaredAsAList}, for a static field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void vectorInAStaticFieldDeclaredAsAList(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithVectorAsList.class.getName(),
                "ALL",
                holds("java.util.Vector"),
                EnumConstantStatePrograms::addsToStaticVectorAsList);
    }

    /**
     * The class of the constant has the access; the message names the enum, which declares the
     * field.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void staticFieldUsedInAConstantWithABody(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.StaticUsedInBody.class.getName(),
                "count",
                NOT_FINAL,
                EnumConstantStatePrograms::countsInStaticFieldFromBody);
    }

    /** The class of the constant declares the field, and the message names that class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void staticFieldOfAConstantWithABody(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.StaticInBody.class.getName() + "$1",
                "own",
                NOT_FINAL,
                EnumConstantStatePrograms::countsInStaticFieldOfBody);
    }

    /**
     * The compiler's array of the constants and its table for the switch are left out: as in Java.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void switchOverAllConstants(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, 11, EnumConstantStatePrograms::switchesOverAllConstants);
    }

    /** The map is in a class beside the enum, which every execution sets again: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void stateInAClassBesideTheEnum(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, 1, EnumConstantStatePrograms::countsBesideTheEnum);
    }

    /**
     * The initialiser fills the map through a method, once in the JVM and inside the first check.
     * That is no use by an execution, so the check passes. A later check that uses the map finds
     * one entry, as in Java, and is refused.
     */
    @Test
    void staticMapFilledByTheInitialiser() throws JmcCheckerException {
        nameIsUsable(EnumConstantStatePrograms::usesNameOfRegistered);
        List<Integer> seen = new ArrayList<>();
        refusedStatic(
                "random",
                EnumConstantStatePrograms.FilledByMethod.class.getName(),
                "BY_NAME",
                holds("java.util.HashMap"),
                () -> seen.add(EnumConstantStatePrograms.readsSizeOfFilledMap()));
        assertEquals(List.of(1), seen);
    }

    /** An object of a class of the program without fields has nothing to change: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void objectWithoutFields(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, 8, EnumConstantStatePrograms::usesObjectWithoutFields);
    }

    /** The same in a static field, which holds what the compiler of Kotlin makes: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void companionOfTheEnum(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, 2, EnumConstantStatePrograms::usesCompanion);
    }

    /** Unrefused, the second execution would give 2: one field makes the object state. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void objectWithAField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithPlainObjects.class.getName(),
                "tally",
                holds(EnumConstantStatePrograms.Tally.class.getName()),
                EnumConstantStatePrograms::usesTally);
    }

    /** The same in a static field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void objectWithAFieldInAStaticField(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithPlainObjects.class.getName(),
                "SHARED",
                holds(EnumConstantStatePrograms.Tally.class.getName()),
                EnumConstantStatePrograms::usesSharedTally);
    }

    /** The class declares no field, and its superclass has one. Unrefused, 2 would follow. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void objectThatInheritsAField(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithPlainObjects.class.getName(),
                "named",
                holds(EnumConstantStatePrograms.NamedTally.class.getName()),
                EnumConstantStatePrograms::usesNamedTally);
    }

    /** Pins that a correct program is refused: an Object has no field and counts as a lock. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void plainObject(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithPlainObjects.class.getName(),
                "lock",
                holds("java.lang.Object"),
                EnumConstantStatePrograms::readsLock);
    }

    /** Pins the same for a static field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void plainObjectInAStaticField(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithPlainObjects.class.getName(),
                "LOCK",
                holds("java.lang.Object"),
                EnumConstantStatePrograms::readsSharedLock);
    }

    /**
     * The object is made in the arguments of the constant, where there is no object around it, so
     * it has no field: as in Java.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anonymousObject(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, 8, EnumConstantStatePrograms::callsAnonymous);
    }

    /** The same in a static field: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anonymousObjectInAStaticField(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, 12, EnumConstantStatePrograms::callsSharedAnonymous);
    }

    /** A captured variable is a field. Pins that this correct program is refused. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void anonymousObjectWithACapturedVariable(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithCapturingAnonymous.class.getName(),
                "function",
                holds(EnumConstantStatePrograms.WithCapturingAnonymous.class.getName() + "$1"),
                EnumConstantStatePrograms::callsCapturingAnonymous);
    }

    /** Pins the same for a static field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void anonymousObjectWithACapturedVariableInAStaticField(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.WithCapturingAnonymous.class.getName(),
                "TWO",
                holds(EnumConstantStatePrograms.WithCapturingAnonymous.class.getName() + "$1"),
                EnumConstantStatePrograms::callsSharedCapturingAnonymous);
    }

    /**
     * The object is made in the initialiser of the field and uses the constant, which it has in a
     * field. Pins that this correct program is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void anonymousObjectOfTheConstant(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.WithAnonymousOfConstant.class.getName(),
                "function",
                holds(EnumConstantStatePrograms.WithAnonymousOfConstant.class.getName() + "$1"),
                EnumConstantStatePrograms::callsAnonymousOfConstant);
    }

    /** What can change in a logger is no part of what a program computes: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void logger(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, "jmc.test.own", EnumConstantStatePrograms::readsNameOfLogger);
    }

    /** The same for the other logger of the JDK, in a static field: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void loggerInAStaticField(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy, "jmc.test.shared", EnumConstantStatePrograms::readsNameOfSharedLogger);
    }

    /**
     * Pins a wrong result, a limit that the user guide states: the static initialiser of an enum
     * runs once in the JVM, and what it computes from a field of another class stays. The first
     * execution writes 5 to that field before it uses the enum, the later ones use the enum before
     * the write. Each finds the field set again, to 1. Java gives 5 for the enum in the first one
     * and 1 in the others: "1 5", "1 1", "1 1". If the agent manages static initialisation, see
     * the next test.
     */
    @Test
    void valueComputedByTheInitialiserStays() throws JmcCheckerException {
        assumeNoManagedStatics();
        int[] runs = new int[1];
        assertEquals(
                List.of("1 5", "1 5", "1 5"),
                observe(
                        "random",
                        3,
                        () -> EnumConstantStatePrograms.readsConfigured(runs[0]++ == 0)));
    }

    /**
     * The same program if the agent manages static initialisation: the use of the other class by
     * the initialiser of the enum is refused, in the first execution.
     */
    @Test
    void valueComputedByTheInitialiserWithManagedStatics() {
        assumeManagedStatics();
        int[] runs = new int[1];
        assertEquals(
                "not supported: class "
                        + EnumConstantStatePrograms.Config.class.getName()
                        + " is used by a static initializer that runs once, not in every execution",
                refusalIn(
                        1,
                        "random",
                        List.of(),
                        () -> EnumConstantStatePrograms.readsConfigured(runs[0]++ == 0)));
    }

    /**
     * Pins a wrong result, a documented limit: an access in a class that the agent leaves out is
     * not seen. Java gives 1 in every execution.
     */
    @Test
    void accessInAnIgnoredClassIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 2, 3),
                observe("random", 3, EnumConstantStatePrograms::writesInIgnoredClass));
    }

    /** The read by {@code getInt} is the first access, before the write by {@code setInt}. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void accessByReflection(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.ByReflection.class.getName(),
                "n",
                NOT_FINAL,
                EnumConstantStatePrograms::writesByReflection);
    }

    /** The write is the only access. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void writeOfAnIntByReflection(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.Reflected.class.getName(),
                "written",
                NOT_FINAL,
                EnumConstantStatePrograms::setsIntByReflection);
    }

    /** A static field that is not final, read by {@code Field.get(null)}. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void readOfAStaticFieldByReflection(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.Reflected.class.getName(),
                "count",
                NOT_FINAL,
                EnumConstantStatePrograms::readsStaticByReflection);
    }

    /** In a final static field the object decides. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void readOfAStaticListByReflection(String strategy) {
        refusedStatic(
                strategy,
                EnumConstantStatePrograms.Reflected.class.getName(),
                "ALL",
                holds("java.util.ArrayList"),
                EnumConstantStatePrograms::readsStaticListByReflection);
    }

    /** In a final field of a constant the object decides. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void readOfAListByReflection(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.Reflected.class.getName(),
                "names",
                holds("java.util.ArrayList"),
                EnumConstantStatePrograms::readsListByReflection);
    }

    /** A text and a number in final fields cannot change: as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void readOfValuesByReflection(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy,
                "a 5",
                EnumConstantStatePrograms::readsValuesByReflection);
    }

    /**
     * The refusal for the enum is recorded first. The one for the write of any final field, which
     * follows and ends the task, is not reported.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void writeOfAFinalFieldByReflection(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.Reflected.class.getName(),
                "replaced",
                "it is written by reflection",
                EnumConstantStatePrograms::writesFinalByReflection);
    }

    /** The message names the class of the constant, which declares the field. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void fieldOfABodyByReflection(String strategy) {
        refused(
                strategy,
                EnumConstantStatePrograms.ReflectedBody.class.getName() + "$1",
                "own",
                NOT_FINAL,
                EnumConstantStatePrograms::readsFieldOfBodyByReflection);
    }

    /** By reflection an enum outside the instrumented packages counts too. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void enumOutsideThePackagesByReflection(String strategy) {
        refused(
                strategy,
                LibraryMode.class.getName(),
                "uses",
                NOT_FINAL,
                EnumConstantStatePrograms::readsLibraryModeByReflection);
    }

    /** The constants themselves are no state, in an enum of a library and in one of the JDK. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void constantsOfOtherEnumsByReflection(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy,
                "ONE SECONDS",
                EnumConstantStatePrograms::readsConstantsOfOthersByReflection);
    }

    /** Every field is read, also the array of the constants that the compiler adds. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void allFieldsByReflection(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy,
                "[ONE=ONE, TWO=TWO, number=2]",
                EnumConstantStatePrograms::readsAllFieldsOfHarmless);
    }

    /** The same with a final text. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void allFieldsWithATextByReflection(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(
                strategy,
                "[ONE=ONE, TWO=TWO, number=2, text=TWO!]",
                EnumConstantStatePrograms::readsAllFieldsOfHarmlessWithText);
    }

    /**
     * Outside a check nothing is refused: 5 is set, 1 added. The check after it, which does not use
     * the field, passes.
     */
    @Test
    void reflectionOutsideACheck() throws JmcCheckerException {
        assertEquals(6, EnumConstantStatePrograms.writesReflectedOutside());
        nameIsUsable(EnumConstantStatePrograms::usesNameOfReflectedOutside);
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
