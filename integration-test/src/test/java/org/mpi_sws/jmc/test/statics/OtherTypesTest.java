package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertAllInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.explored;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The first use of static state in an execution, for types that are no ordinary instrumented
 * class: interfaces, whose fields cannot be set again; enums, classes with a finalizer and classes
 * that are not to be instrumented, which use the static fields of others; and classes without
 * static state of their own.
 *
 * <p>The tests are skipped if the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class OtherTypesTest {

    private static final String INTERFACE = "is an interface with a field that is not a constant";

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
        InitialiserLog.take();
    }

    /** Asserts that a check ends because of a field of the given interface. */
    private static void refusedFor(Class<?> type, String strategy, Runnable program) {
        assertRefused(strategy, program, type.getName() + " " + INTERFACE);
    }

    /** A read of a field that holds an object. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void objectOfAnInterfaceIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithObject.class, strategy, OtherTypesPrograms::readsObject);
    }

    /** A read of a field that holds an array. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void arrayOfAnInterfaceIsRefused(String strategy) {
        refusedFor(OtherTypesPrograms.WithArray.class, strategy, OtherTypesPrograms::readsArray);
    }

    /** A read that names a class which inherits the field; the message names the interface. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldOfAnInterfaceIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithObject.class,
                strategy,
                OtherTypesPrograms::readsInheritedObject);
    }

    /** A read in a static method of the interface itself. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldReadInAStaticMethodOfTheInterfaceIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithStaticMethod.class,
                strategy,
                OtherTypesPrograms::readsThroughStaticMethod);
    }

    /** Compile-time constants need no initialisation: a class can use them as in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void constantsOfAnInterfaceAreNotRefused(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "5a 1 6", OtherTypesPrograms.UsesConstants::run);
    }

    /**
     * The initialisation of a class initialises an interface with a default method, here by the
     * creation of an object.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void newObjectWithDefaultMethodIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithDefault.class,
                strategy,
                OtherTypesPrograms::createsStatefulWithDefault);
    }

    /** As the test before, by the call of a static method. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void staticCallOfClassWithDefaultMethodIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithDefault.class,
                strategy,
                OtherTypesPrograms::callsStatefulWithDefault);
    }

    /** The class implements an interface that extends the one with the default method. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void indirectDefaultMethodIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithDefault.class,
                strategy,
                OtherTypesPrograms::createsStatefulExtendsWithDefault);
    }

    /** The same holds for a class that has no static state itself. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void defaultMethodOfAClassWithoutStaticsIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithDefault.class,
                strategy,
                OtherTypesPrograms::createsStatelessWithDefault);
    }

    /**
     * Without a default method the interface is initialised by a use of its field only, which the
     * program does not make.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void interfaceWithoutDefaultMethodIsNotRefused(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy, "1 2", OtherTypesPrograms::implementsWithoutDefault);
    }

    /** Outside a check the field is that of the JVM, and its use is not refused. */
    @Test
    void fieldOfAnInterfaceOutsideACheck() {
        assertNotNull(OtherTypesPrograms.ReadOutside.LOCK);
    }

    /** The method of an enum is the first to use a class, and finds the initial value. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumReadsInitialValue(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 4, OtherTypesPrograms::readByEnum);
    }

    /** As the test before, for a class with a finalizer. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void classWithFinalizerReadsInitialValue(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 4, OtherTypesPrograms::readByClassWithFinalizer);
    }

    /** As the test before, for a class that is not to be instrumented. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void ignoredClassReadsInitialValue(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 4, OtherTypesPrograms::readByIgnoredClass);
    }

    /**
     * The constructor of an enum constant runs once in the JVM. In Java it reads 4 in every
     * execution; here the read would be missing from all executions but the first.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void constructorOfAnEnumThatReadsAStaticIsRefused(String strategy) {
        refusedInRunOnce(strategy, () -> OtherTypesPrograms.enumWithState(strategy));
    }

    /** The same holds for the static initialiser of a class with a finalizer. */
    @Test
    void initialiserOfClassWithFinalizerIsRefused() {
        refusedInRunOnce("random", OtherTypesPrograms::readsStateOfClassWithFinalizer);
    }

    /** The same holds for the static initialiser of a class that is not to be instrumented. */
    @Test
    void initialiserOfIgnoredClassIsRefused() {
        refusedInRunOnce("random", OtherTypesPrograms::readsStateOfIgnoredClass);
    }

    /**
     * The same holds for an interface. The call of its static method initialises it, and is not
     * refused for the field of the interface, which the method does not read.
     */
    @Test
    void initialiserOfInterfaceIsRefused() {
        refusedInRunOnce("random", OtherTypesPrograms::callsMethodOfInterfaceWithState);
    }

    /** Asserts that a check ends because an initialiser that runs once reads the static field. */
    private static void refusedInRunOnce(String strategy, Runnable program) {
        assertRefused(
                strategy,
                program,
                OtherTypesPrograms.ConstructorSource.class.getName()
                        + " is used by a static initializer that runs once");
    }

    /**
     * A static method reads the field of an interface by its simple name; the class file then names
     * the class itself as the owner. Java gives 1 in every execution.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldReadInAStaticMethodIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithCounter.class,
                strategy,
                OtherTypesPrograms.CountsInInheritedArray::inStaticMethod);
    }

    /** As the test before, in a constructor. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldReadInAConstructorIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithCounter.class,
                strategy,
                OtherTypesPrograms::countsInConstructor);
    }

    /** As the test before, in a method of an object. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldReadInAMethodIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithCounter.class,
                strategy,
                OtherTypesPrograms::countsInMethod);
    }

    /** As the test before, in a static method of an enum. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldReadInAnEnumIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithCounter.class,
                strategy,
                OtherTypesPrograms.EnumCounts::run);
    }

    /** As the test before, in a static method of a class with a finalizer. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldReadInAClassWithFinalizerIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithCounter.class,
                strategy,
                OtherTypesPrograms.FinalizerCounts::run);
    }

    /** As the test before, in a class that is not to be instrumented. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldReadInAnIgnoredClassIsRefused(String strategy) {
        refusedFor(
                OtherTypesPrograms.WithCounter.class,
                strategy,
                OtherTypesPrograms.IgnoredCounts::run);
    }

    /**
     * The initialiser of a subclass changes a field that it inherits. JMC runs it in every
     * execution, so the field is 6 as in Java.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserChangesInheritedField(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "6 6", OtherTypesPrograms::managedIncrements);
    }

    /** The JVM runs the initialiser of a class with a finalizer once. Java gives 6 every time. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserOfFinalizerClassThatChangesInheritedFieldIsRefused(String strategy) {
        assertRefused(
                strategy,
                () -> OtherTypesPrograms.finalizerIncrements(strategy),
                OtherTypesPrograms.CountBase.class.getName()
                        + " is used by a static initializer that runs once");
    }

    /** The same holds for a class that is not to be instrumented. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserOfIgnoredClassThatChangesInheritedFieldIsRefused(String strategy) {
        assertRefused(
                strategy,
                () -> OtherTypesPrograms.ignoredIncrements(strategy),
                OtherTypesPrograms.CountBase.class.getName()
                        + " is used by a static initializer that runs once");
    }

    /**
     * Two threads create objects of a class without static state, and are so the first to use its
     * superclass, which has some. The superclass is a late class of two tasks.
     */
    @Test
    void lateSuperclassOfTwoThreadsIsRefusedUnderTrust() {
        assertRefused(
                "trust",
                OtherTypesPrograms::twoThreadsCreateSub,
                OtherTypesPrograms.Base.class.getName() + " is first used after a thread");
    }

    /** Under the other strategies one of the threads initialises the superclass. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void lateSuperclassOfTwoThreadsIsInitialisedOnce(String strategy) throws JmcCheckerException {
        List<List<Object>> seen =
                observe(
                        strategy,
                        10,
                        () -> {
                            Object sum = OtherTypesPrograms.twoThreadsCreateSub();
                            return List.of(sum, InitialiserLog.take());
                        });
        assertEquals(10, seen.size(), "executions");
        assertAllInitial(List.of(2, List.of("initialiser")), seen, strategy);
    }

    /**
     * Main has used the superclass before it creates the threads. They write to different
     * objects, so the program has one execution up to equivalence.
     */
    @Test
    void superclassUsedByMainFirstIsNotRefusedUnderTrust() throws JmcCheckerException {
        assertEquals(
                Map.of(2, 1), explored(OtherTypesPrograms::twoThreadsCreateSubAfterMainUsedBase));
    }

    /** A class without static state in it and its superclasses is never late. */
    @Test
    void classWithoutStaticStateIsNotRefusedUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(2, 1), explored(OtherTypesPrograms::twoThreadsCreatePlain));
    }

    /** One thread alone uses the late superclass; main reads its write or the initial 0. */
    @Test
    void lateSuperclassOfOneThreadUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(0, 1, 7, 1), explored(OtherTypesPrograms::oneThreadCreatesSub));
    }
}
