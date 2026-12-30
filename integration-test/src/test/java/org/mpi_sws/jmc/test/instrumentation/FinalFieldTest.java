package org.mpi_sws.jmc.test.instrumentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.state.StateStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Final fields that another thread can read before the constructor writes them. The results of each program
 * are derived by hand: one execution for each combination of values that the reading thread can see.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FinalFieldTest {

    @TempDir Path reports;

    private enum Program {
        STARTS_THREAD(FinalFieldPrograms::startsThread, "0", "1"),
        ORDER_OF_WRITES(
                FinalFieldPrograms::readsInTheOrderOfTheWrites, "0 null", "0 1", "1 null", "1 1"),
        OTHER_ORDER(FinalFieldPrograms::readsInTheOtherOrder, "0 null", "1 null", "1 1"),
        OTHER_CLASS(FinalFieldPrograms::readByAnotherClass, "0", "1"),
        SUPERCLASS(FinalFieldPrograms::superclassStartsThread, "0", "1"),
        STORED(FinalFieldPrograms::isStoredElsewhere, "none", "0", "1"),
        METHOD(FinalFieldPrograms::startsThreadInAMethod, "0", "1"),
        AT_THE_END(FinalFieldPrograms::startsThreadAtTheEnd, "1"),
        BY_A_RACE(FinalFieldPrograms::publishedByARace, "none", "1"),
        HASH_CODE(FinalFieldPrograms::immutableWithHashCode, "1k1"),
        INHERITED_HASH_CODE(FinalFieldPrograms::earlyWithInheritedHashCode, "0 1", "1 1"),
        RECORD(FinalFieldPrograms::earlyRecord, "none", "0", "1"),
        THROWABLE(FinalFieldPrograms::startsThreadInAThrowable, "0", "7");

        final Supplier<String> body;
        final List<String> results;

        Program(Supplier<String> body, String... results) {
            this.body = body;
            this.results = List.of(results);
        }
    }

    private JmcModelCheckerReport check(
            SchedulingStrategy strategy, int iterations, Runnable program) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyConstructor(config -> strategy)
                                .numIterations(iterations)
                                .reportPath(reports.toString())
                                .build())
                .check(new JmcFunctionalTestTarget("final-fields", program::run));
    }

    /** trust shows each result in exactly one execution, whichever task it runs first. */
    @ParameterizedTest
    @EnumSource(Program.class)
    void trust(Program program) throws Exception {
        for (TrustStrategy.SchedulingPolicy policy : TrustStrategy.SchedulingPolicy.values()) {
            for (long seed = 1; seed <= 3; seed++) {
                List<String> seen = new ArrayList<>();
                JmcModelCheckerReport report =
                        check(
                                new TrustStrategy(seed, policy, false, reports.toString()),
                                100,
                                () -> seen.add(program.body.get()));
                List<String> expected = new ArrayList<>(program.results);
                expected.sort(null);
                seen.sort(null);
                assertEquals(expected, seen, policy + ", seed " + seed);
                assertEquals(expected.size(), report.getTotalIterations(), policy + "");
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Program.class)
    void random(Program program) throws Exception {
        List<String> seen = new ArrayList<>();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("random")
                                .seed(1L)
                                .numIterations(1000)
                                .reportPath(reports.toString())
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "final-fields", () -> seen.add(program.body.get())));
        assertEquals(new TreeSet<>(program.results), new TreeSet<>(seen));
    }

    /** JMC does not see that toString() reads the component. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    void aGeneratedMethodOfAnEarlyRecordIsRefused(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .strategyType(strategy)
                                                        .seed(1L)
                                                        .numIterations(100)
                                                        .reportPath(reports.toString())
                                                        .build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "record",
                                                        FinalFieldPrograms::textOfAnEarlyRecord)));
        assertTrue(
                e.getMessage().startsWith("not supported: ")
                        && e.getMessage().contains("Early.toString(), generated for a record"),
                e.getMessage());
    }

    private JmcModelCheckerReport checkWithTrust(Runnable program) throws Exception {
        return check(
                new TrustStrategy(
                        1L, TrustStrategy.SchedulingPolicy.FIFO, false, reports.toString()),
                100,
                program);
    }

    /** The reads of the field are no events, so a write by reflection cannot be ordered with them. */
    @Test
    void aWriteByReflectionIsRefused() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> checkWithTrust(FinalFieldPrograms::writtenByReflection));
        assertTrue(
                e.getMessage().startsWith("not supported: a write to the final field ")
                        && e.getMessage().endsWith(".v by reflection"),
                e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWriteByDeserializationIsNamedInTheReport(boolean ownStream) throws Exception {
        List<Integer> seen = new ArrayList<>();
        JmcModelCheckerReport report =
                checkWithTrust(() -> seen.add(FinalFieldPrograms.deserialized(ownStream)));
        assertEquals(List.of(5), seen);
        assertTrue(
                report.getLimits().toString().contains("a write of a field by deserialization"),
                report.getLimits().toString());
    }

    @Test
    void aProgramWithoutSuchWritesHasNoLimit() throws Exception {
        assertEquals(List.of(), checkWithTrust(FinalFieldPrograms::publishedByARace).getLimits());
    }

    /** Counts the events of a check by type, and those that name the field of a message. */
    private static final class Events {
        final Map<String, Integer> counts = new TreeMap<>();
        int ofFinalFields;

        void add(JmcRuntimeEvent event) {
            counts.merge(event.getType().name(), 1, Integer::sum);
            if (event.getParams() != null && "v".equals(event.getParam("name"))) {
                ofFinalFields++;
            }
        }
    }

    private SchedulingStrategy counting(String name, Events events) {
        String path = reports.toString();
        return switch (name) {
            case "must" ->
                    new MustStrategy(1L, path) {
                        @Override
                        public void updateEvent(JmcRuntimeEvent event) {
                            events.add(event);
                            super.updateEvent(event);
                        }
                    };
            case "mp-state" ->
                    new StateStrategy(1L, path) {
                        @Override
                        public void updateEvent(JmcRuntimeEvent event) {
                            events.add(event);
                            super.updateEvent(event);
                        }
                    };
            case "mp-random" ->
                    new MpRandomSchedulingStrategy(1L, path) {
                        @Override
                        public void updateEvent(JmcRuntimeEvent event) {
                            events.add(event);
                            super.updateEvent(event);
                        }
                    };
            default -> throw new IllegalArgumentException(name);
        };
    }

    /**
     * The strategies for message passing get no event for a final field, whatever the constructor does: the
     * same program with a record, whose fields are never reported, has the same events.
     */
    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-state", "mp-random"})
    void messagePassingKeepsItsEvents(String strategy) throws Exception {
        Events early = new Events();
        JmcModelCheckerReport first =
                check(counting(strategy, early), 200, () -> FinalFieldPrograms.messages(true));
        Events record = new Events();
        JmcModelCheckerReport second =
                check(counting(strategy, record), 200, () -> FinalFieldPrograms.messages(false));
        assertEquals(0, early.ofFinalFields);
        assertEquals(record.counts, early.counts);
        assertEquals(second.getTotalIterations(), first.getTotalIterations());
        assertTrue(early.counts.get("MP_SEND_EVENT") >= 3, early.counts.toString());
    }
}
