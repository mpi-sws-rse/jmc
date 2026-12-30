package org.mpi_sws.jmc.mp.cutoff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpHarnessAccess;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.HostileAssertion;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.Mode;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The harness of a process under a strategy that judges failures (DESIGN-A.md 4.5, "Harness of the cutoff mode"; L14,
 * L23 and L31), with a strategy of the test in place of the tool's, so that the strategy itself can throw. No
 * verdict. Public for the runs on virtual threads ({@code api.mp.LifecycleVirtualThreadsTest}). The check runs on a
 * thread of its own, and after a throw at FINISH it does not end: main waits for the process. No other check can run
 * beside it, so each case has a JVM of its own. Expected, from {@link FaultCases} (THROW, DELIVER) and the table
 * BodyEnd:
 *
 * <pre>
 * the strategy throws at START         toolFault(HARNESS) first; the body does not run
 * the strategy throws at FINISH        toolFault(HARNESS) first; the body has run
 * the first confirm is false           toolFault(DELIVERY) first; the body does not run
 * it throws at a send, receive,        BodyEnd is TOOL, although the body swallows the exception and ends by an
 *   choice                             AssertionError
 * normal return                        RETURNED, failed = false, failure = "null"
 * the body throws                      THREW, failed = true, failure = the class name, and the very same object; none
 *                                      of its methods is called
 * </pre>
 */
public class LifecycleHarnessTest {

    private static final CommunicationModel M = CommunicationModel.ASYN;
    private static final String REPORT = "build/test-results/cutoff-lifecycle/harness";

    /** mp-random that judges failures: it notes the faults and the ends, and can throw at one type of event. */
    private static final class Judge extends MpRandomSchedulingStrategy implements TrustedFailures {
        final List<String> faults = new CopyOnWriteArrayList<>();
        final List<String> ends = new CopyOnWriteArrayList<>();
        final CountDownLatch finished = new CountDownLatch(1);
        volatile Throwable thrown;
        private final JmcRuntimeEvent.Type throwsAt;
        private final boolean confirms;
        private volatile boolean active;
        private volatile boolean ended;

        Judge(JmcRuntimeEvent.Type throwsAt, boolean confirms) {
            super(1L, REPORT);
            this.throwsAt = throwsAt;
            this.confirms = confirms;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            active = true;
            super.initIteration(iteration, report);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            MpHarnessAccess.Snapshot caller = MpHarnessAccess.current();
            if (caller != null) {
                if (event.getType() == JmcRuntimeEvent.Type.FINISH_EVENT) {
                    thrown = caller.thrown();
                    ends.add(caller.end() + " " + event.getParams().get("failed") + " "
                            + event.getParams().get("failure"));
                }
                if (event.getType() == throwsAt) {
                    throw new IllegalStateException("fault at " + throwsAt);
                }
            }
            super.updateEvent(event);
        }

        @Override
        public void resetIteration(int iteration) {
            ended = true;
            super.resetIteration(iteration);
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            active = false;
            super.teardown(report);
        }

        @Override
        public boolean active() {
            return active;
        }

        @Override
        public boolean usesCheckpoints() {
            return active;
        }

        @Override
        public boolean refuseCallInEvaluation() {
            return false;
        }

        @Override
        public long iteration() {
            return 1;
        }

        @Override
        public boolean confirm(Object answer) {
            return confirms;
        }

        @Override
        public boolean iterationEnded(long iteration) {
            return ended;
        }

        @Override
        public void toolFault(Fault fault) {
            faults.add(fault.name());
        }
    }

    /** Runs one process under the judge, and returns when the end of its body was reported. */
    private static Judge judge(JmcRuntimeEvent.Type throwsAt, boolean confirms, VerdictCases.Code body)
            throws Exception {
        Judge j = new Judge(throwsAt, confirms);
        Runnable main = () -> {
            MpProcess.Pending p = MpProcess.create("p");
            p.start(() -> VerdictCases.raw(body)).await();
        };
        Thread check = new Thread(() -> {
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> j).numIterations(1)
                        .seed(1L).reportPath(REPORT).build())
                        .check(new JmcFunctionalTestTarget("harness", main::run));
            } catch (Exception | Error e) {
                System.out.println("harness check ended by " + e.getClass().getName());
            } finally {
                j.finished.countDown();
            }
        }, "harness-check");
        check.setDaemon(true);
        check.start();
        // The check may hang after a fault of the strategy; the end of the process is what counts.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (j.ends.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        j.finished.await(3, TimeUnit.SECONDS);
        System.out.println("HARNESS " + throwsAt + " " + confirms + " faults " + j.faults + " ends " + j.ends);
        return j;
    }

    private static void assertNothingBad() {
        assertEquals(List.of(), LifecycleObs.seen().stream().filter(s -> s.startsWith(LifecycleObs.BAD)).toList());
    }

    private static void alone(String name) throws Exception {
        LifecycleJvm.Child child = LifecycleJvm.start(List.of(), Child.class, List.of(name), 120_000);
        child.out().lines().filter(l -> l.startsWith("HARNESS ")).forEach(System.out::println);
        assertEquals(List.of(LifecycleJvm.RESULT + "\tok"), child.results(), () -> name + ":\n" + child.out());
    }

    @Test
    public void startThrows_bodyNotEntered() throws Exception {
        alone("startThrows");
    }

    @Test
    public void finishThrows_isAFaultOfTheHarness() throws Exception {
        alone("finishThrows");
    }

    @Test
    public void firstConfirmationFails_bodyNotEntered() throws Exception {
        alone("firstConfirmationFails");
    }

    @Test
    public void sendThrows_endIsTool() throws Exception {
        alone("sendThrows");
    }

    @Test
    public void receiveThrows_endIsTool() throws Exception {
        alone("receiveThrows");
    }

    @Test
    public void choiceThrows_endIsTool() throws Exception {
        alone("choiceThrows");
    }

    @Test
    public void normalReturn_finishWithNull() throws Exception {
        alone("normalReturn");
    }

    @Test
    public void assertion_isHandedOverUntouched() throws Exception {
        alone("assertion");
    }

    /** Runs one case in its JVM. */
    static final class Child {

        public static void main(String[] args) {
            String out = "ok";
            try {
                switch (args[0]) {
                    case "startThrows" -> startThrows();
                    case "finishThrows" -> finishThrows();
                    case "firstConfirmationFails" -> firstConfirmationFails();
                    case "sendThrows" -> sendThrows();
                    case "receiveThrows" -> receiveThrows();
                    case "choiceThrows" -> choiceThrows();
                    case "normalReturn" -> normalReturn();
                    case "assertion" -> assertion();
                    default -> throw new IllegalArgumentException(args[0]);
                }
            } catch (Throwable t) {
                out = "threw " + t.toString().replace('\n', ' ');
            }
            System.out.println("\n" + LifecycleJvm.RESULT + "\t" + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    // ---------------------------------------------------------------- the cases, in the JVM of the child

    private static void startThrows() throws Exception {
        boolean[] ran = {false};
        Judge j = judge(JmcRuntimeEvent.Type.START_EVENT, true, () -> ran[0] = true);
        assertFalse(j.faults.isEmpty(), "a fault is recorded");
        assertEquals("HARNESS", j.faults.get(0));
        assertFalse(ran[0], "the body ran");
    }

    private static void finishThrows() throws Exception {
        boolean[] ran = {false};
        Judge j = judge(JmcRuntimeEvent.Type.FINISH_EVENT, true, () -> ran[0] = true);
        assertFalse(j.faults.isEmpty(), "a fault is recorded");
        assertEquals("HARNESS", j.faults.get(0));
        assertTrue(ran[0], "the body ran");
    }

    private static void firstConfirmationFails() throws Exception {
        boolean[] ran = {false};
        Judge j = judge(null, false, () -> ran[0] = true);
        assertFalse(j.faults.isEmpty(), "a fault is recorded");
        assertEquals("DELIVERY", j.faults.get(0));
        assertFalse(ran[0], "the body ran");
    }

    private static void failedRequest(JmcRuntimeEvent.Type type, VerdictCases.Code call) throws Exception {
        Judge j = judge(type, true, () -> {
            VerdictCases.swallow(call);
            throw new AssertionError("after a throw of the strategy");
        });
        assertTrue(LifecycleObs.seen().contains("call-failed"), "the call failed");
        assertEquals(List.of("TOOL true java.lang.AssertionError"), j.ends);
        assertNothingBad();
    }

    private static void sendThrows() throws Exception {
        failedRequest(JmcRuntimeEvent.Type.MP_SEND_EVENT,
                () -> Channel.send(M, Tid.of(2), new VerdictCases.Msg(1)));
    }

    private static void receiveThrows() throws Exception {
        failedRequest(JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT, () -> Channel.recv(M));
    }

    private static void choiceThrows() throws Exception {
        failedRequest(JmcRuntimeEvent.Type.ND_EVENT, () -> Nondet.chooseIndex(2));
    }

    private static void normalReturn() throws Exception {
        Judge j = judge(null, true, VerdictCases::goodCalls);
        assertEquals(List.of("RETURNED false null"), j.ends);
        assertEquals(List.of(), j.faults);
        assertNothingBad();
    }

    private static void assertion() throws Exception {
        AssertionError e = new HostileAssertion(Mode.THROWS);
        Judge j = judge(null, true, () -> {
            throw e;
        });
        assertEquals(List.of("THREW true " + HostileAssertion.class.getName()), j.ends);
        // no assertion method gets the object: it would be formatted
        assertTrue(j.thrown == e, "the object that was thrown");
        assertNothingBad();
    }
}
