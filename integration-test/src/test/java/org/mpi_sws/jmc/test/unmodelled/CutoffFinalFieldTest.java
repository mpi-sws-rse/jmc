package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.strategies.must.CutoffRun;

import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A cutoff run of a program whose message class sends itself from its constructor, before it writes a final field. The
 * agent then takes the field for a shared one. A cutoff run has no shared memory, so the class gets the same verdict as
 * one that writes the field first. Each run has a JVM of its own.
 */
class CutoffFinalFieldTest {

    private static final String RESULT = "FINAL-FIELD ";

    @TempDir
    Path directory;

    private String run(boolean agent, String name) throws Exception {
        List<String> command = new ArrayList<>(List.of(System.getProperty("java.home") + "/bin/java", "-ea"));
        if (agent) {
            command.add(ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                    .filter(a -> a.startsWith("-javaagent:") && a.contains("jmcRuntimeJarPath")).findFirst()
                    .orElseThrow(() -> new AssertionError("this test needs a JVM with the agent")));
        }
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Child.class.getName(), name));
        Path out = directory.resolve(agent + "-" + name.replace('/', '-'));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile());
        Process jvm = builder.start();
        try {
            assertTrue(jvm.waitFor(120, TimeUnit.SECONDS), name + ": the child does not end");
        } finally {
            jvm.destroyForcibly().waitFor();
        }
        String all = Files.readString(out);
        String line = all.lines().filter(l -> l.startsWith(RESULT)).findFirst().orElse("no result\n" + all);
        System.out.println((agent ? "with" : "without") + " the agent, " + name + ": " + line);
        return line;
    }

    private void sameVerdict(boolean agent, String verdict) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String kind : List.of("class", "record")) {
            for (String where : List.of("guard", "outside")) {
                for (String when : List.of("written-first", "sent-first")) {
                    String name = kind + "/" + where + "/" + when;
                    String line = run(agent, name);
                    if (!line.startsWith(RESULT + verdict)) {
                        wrong.add(name + ": " + line);
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void withoutTheAgent_isSafe() throws Exception {
        sameVerdict(false, "Verdict[kind=SAFE, ");
    }

    /** With an agent no run is SAFE; the reason says that nothing else was wrong. */
    @Test
    void withTheAgent_isAsForAnyProgram() throws Exception {
        sameVerdict(true, "Verdict[kind=UNKNOWN, reason=ISOLATION_RUN, ");
    }

    static final class Child {

        private Child() {}

        /** Two objects are the same message, whatever the number is: it can be read before it is written. */
        private abstract static class Box implements MpMessage {
            /** The class itself reads its field: only there does the agent know that it is final. */
            abstract int number();

            @Override
            public boolean equals(Object other) {
                return other != null && other.getClass() == getClass();
            }

            @Override
            public int hashCode() {
                return 1;
            }
        }

        private static final class SentFirst extends Box {
            final int number;

            SentFirst(Tid to) {
                Channel.send(CommunicationModel.ASYN, to, this);
                number = 1;
            }

            @Override
            int number() {
                return number;
            }
        }

        private static final class WrittenFirst extends Box {
            final int number;

            WrittenFirst(Tid to) {
                number = 1;
                Channel.send(CommunicationModel.ASYN, to, this);
            }

            @Override
            int number() {
                return number;
            }
        }

        private record RecordSentFirst(Tid to, int number) implements MpMessage {
            RecordSentFirst(Tid to, int number) {
                Channel.send(CommunicationModel.ASYN, to, this);
                this.to = to;
                this.number = number;
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof RecordSentFirst;
            }

            @Override
            public int hashCode() {
                return 1;
            }
        }

        private record RecordWrittenFirst(Tid to, int number) implements MpMessage {
            RecordWrittenFirst(Tid to, int number) {
                this.to = to;
                this.number = number;
                Channel.send(CommunicationModel.ASYN, to, this);
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof RecordWrittenFirst;
            }

            @Override
            public int hashCode() {
                return 1;
            }
        }

        private static int number(MpMessage m) {
            return m instanceof Box b ? b.number()
                    : m instanceof RecordSentFirst s ? s.number() : ((RecordWrittenFirst) m).number();
        }

        private static void program(boolean record, boolean guard, boolean sentFirst) {
            MpProcess.Handle reader = MpProcess.spawn("reader", () -> {
                MpMessage m = guard ? Channel.recv(CommunicationModel.ASYN, x -> number(x) >= 0)
                        : Channel.recv(CommunicationModel.ASYN);
                if (!guard && number(m) < 0) {
                    throw new AssertionError("no number is negative");
                }
            });
            Tid to = reader.tid();
            MpProcess.spawn("sender", () -> {
                if (record) {
                    Object made = sentFirst ? new RecordSentFirst(to, 1) : new RecordWrittenFirst(to, 1);
                } else {
                    Object made = sentFirst ? new SentFirst(to) : new WrittenFirst(to);
                }
            });
        }

        public static void main(String[] args) throws Exception {
            String[] c = args[0].split("/");
            String out;
            try {
                // Not public: a cutoff run has no launcher yet.
                Method run = CutoffRun.class.getDeclaredMethod("run", Runnable.class, CutoffRun.Options.class);
                run.setAccessible(true);
                Runnable program = () -> program(c[0].equals("record"), c[1].equals("guard"),
                        c[2].equals("sent-first"));
                CutoffRun.Options options =
                        CutoffRun.Options.defaults().withReportPath("build/test-results/cutoff-final-field");
                out = "" + ((CutoffRun.Result) run.invoke(null, program, options)).verdict();
            } catch (InvocationTargetException e) {
                out = "threw " + e.getCause();
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
