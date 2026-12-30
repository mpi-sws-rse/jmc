package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.strategies.mp.ApiCallers;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;

/**
 * JMC tells a cutoff run of what it refuses, also if the program catches the exception and fails an assertion then:
 * without the call the verdict would be UNSAFE. Each case runs in a JVM of its own.
 */
class CutoffRunIsToldTest {

    private static final String RESULT = "TOLD ";

    private static String run(String name) throws Exception {
        return PlainThreadTest.run(Child.class, RESULT, name);
    }

    /** The control: the same program without the refusal. */
    @Test
    void withoutARefusal() throws Exception {
        assertEquals(RESULT + "UNSAFE", run("none"));
    }

    @Test
    void aCaughtRefusal() throws Exception {
        assertEquals(RESULT + "UNKNOWN REFUSED not supported: x", run("refuse"));
    }

    @Test
    void aCaughtMissingAnswer() throws Exception {
        String line = run("unanswered");
        assertEquals(RESULT + "UNKNOWN REFUSED", line.substring(0, Math.min(line.length(), 20)), line);
    }

    /** What was refused before the run is not told to it. */
    @Test
    void aRefusalBeforeTheRun() throws Exception {
        assertEquals(RESULT + "SAFE", run("outside"));
    }

    /** Told first, recorded then: who sees the record finds the verdict latched. */
    @Test
    void toldBeforeTheRecord() throws Exception {
        assertEquals(RESULT + "UNKNOWN REFUSED not supported: x, first told", run("order"));
    }

    static final class Child {
        private static volatile String order = "";
        private static volatile TrustedFailures control;

        private static void caught(Executable call) {
            try {
                call.execute();
            } catch (JmcUnsupportedFeatureException | JmcUnsupportedEventException e) {
                // what a program can do
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        /** The control of the run, which notes in addition whether the refusal was on record when it was told. */
        private static TrustedFailures looksAtTheRecord(TrustedFailures run) {
            return (TrustedFailures)
                    Proxy.newProxyInstance(
                            Child.class.getClassLoader(),
                            new Class<?>[] {TrustedFailures.class},
                            (proxy, method, arguments) -> {
                                if (method.getName().equals("noteRefusal") && order.isEmpty()) {
                                    order = JmcRefusal.refused() == null ? ", first told" : ", first recorded";
                                }
                                return method.invoke(run, arguments);
                            });
        }

        private static void refusal(String name) {
            switch (name) {
                case "refuse" -> caught(() -> JmcRefusal.refuse("x"));
                case "order" -> {
                    ApiCallers.watch(looksAtTheRecord(control));
                    caught(() -> JmcRefusal.refuse("x"));
                }
                case "unanswered" ->
                        caught(
                                () -> {
                                    throw JmcRuntime.unanswered(
                                            JmcRuntimeEvent.Type.REACTIVE_EVENT_RANDOM_VALUE, "a test");
                                });
                default -> { }
            }
        }

        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Options options =
                        CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-is-told");
                if (args[0].equals("outside")) {
                    JmcRefusal.refuse("x");
                }
                Verdict v =
                        CutoffRun.run(
                                        () ->
                                                MpProcess.create("p")
                                                        .start(
                                                                () -> {
                                                                    Nondet.chooseIndex(2);
                                                                    refusal(args[0]);
                                                                    JmcAssert.check(args[0].equals("outside"));
                                                                }),
                                        options,
                                        run -> {
                                            control = run;
                                            return new MustStrategy(run);
                                        })
                                .verdict();
                out = v.kind() + (v.reason() == null ? "" : " " + v.reason() + " " + v.detail()) + order;
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
