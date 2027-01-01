package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordinary {@code must}, mode off, has the same numbers of complete and blocked executions as {@link C5Oracle} for the
 * programs in which no guard tells a message from its copy. So the comparison of the two modes without cuts goes
 * through the oracle (section 7). The copy has the roles of the message. Outside are guards that see the class of a
 * container, or an accessor that does not return its component: see section 5.
 */
@Timeout(value = 600, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C5ModeOffTest {

    /** The numbers of {@code must}, as {@code complete blocked iterations}. */
    private static String count(C5Program p) throws Exception {
        String path = "build/test-results/c5/off";
        MustStrategy s = new MustStrategy(1L, path);
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                .numIterations(10_000).seed(1L).reportPath(path).build())
                .check(new JmcFunctionalTestTarget(p.name(), p.main()::run));
        assertTrue(s.exhausted(), p.name() + " exhausted");
        return s.distinctCompleteGraphs() + " " + s.distinctBlockedGraphs() + " " + s.iterations();
    }

    static void compare(List<C5Program> programs) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (C5Program p : programs) {
            C5Oracle.Result o = C5Oracle.explore(p, 100_000);
            String expected = o.complete() + " " + o.blocked() + " " + o.terminals().size();
            String found = count(p);
            if (!found.equals(expected)) {
                wrong.add(p.name() + " " + p.model() + ": " + found + ", expected " + expected);
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void countedPrograms() throws Exception {
        List<C5Program> programs = new ArrayList<>();
        C5Programs.COUNTED.values().forEach(c -> {
            programs.add(c.make().apply(CommunicationModel.ASYN));
            programs.add(c.make().apply(CommunicationModel.P2P));
        });
        compare(programs);
    }

    private static void random(CommunicationModel model) throws Exception {
        List<C5Program> programs = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            programs.add(C5Programs.pick(i, model, false, false));
        }
        compare(programs);
    }

    @Test
    void randomAsyn() throws Exception {
        random(CommunicationModel.ASYN);
    }

    @Test
    void randomP2p() throws Exception {
        random(CommunicationModel.P2P);
    }

    private static final List<CommunicationModel> MODELS = List.of(CommunicationModel.ASYN, CommunicationModel.P2P);

    /**
     * N5, mode off: the copy on which a guard is tested has the roles of the message. So the receive reads the only
     * message, and the assertion after it fails.
     */
    @Test
    void roleGuardIsTestedOnACopy() {
        for (String name : List.of("role", "roleHeld")) {
            for (CommunicationModel m : MODELS) {
                JmcCheckerException e = assertThrows(JmcCheckerException.class,
                        () -> count(C5Programs.PAYLOAD.get(name).make().apply(m)), name + " " + m);
                assertTrue(String.valueOf(e.getMessage()).contains("the program's own"), name + " " + m + ": " + e);
            }
        }
    }

    /** The mirror image: a guard that wants no role rejects the only message, and the receiver blocks. */
    @Test
    void guardForNoRoleRejects() throws Exception {
        for (CommunicationModel m : MODELS) {
            assertEquals("0 1 1", count(C5Programs.PAYLOAD.get("noRole").make().apply(m)), m.toString());
        }
    }

    /** Guards on roles with revisits, replays and a non-blocking receive. */
    @Test
    void roleGuardsHaveTheCountsOfTheOracle() throws Exception {
        List<C5Program> programs = new ArrayList<>();
        for (String name : List.of("noRole", "roleRevisit", "rolePopped", "tryRole")) {
            MODELS.forEach(m -> programs.add(C5Programs.PAYLOAD.get(name).make().apply(m)));
        }
        compare(programs);
    }
}
