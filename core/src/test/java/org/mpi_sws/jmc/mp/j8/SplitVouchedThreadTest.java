package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.runtime.CheckLimits;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * A thread of a library that lives on, for which the user vouches with {@code jmc.threads.vouched}. The result must name
 * it, and a worker of a split run has no way to do so.
 */
@Timeout(600)
class SplitVouchedThreadTest {

    /** Four clients send their numbers to main. */
    public static class Orders implements MpProgram {

        /**
         * A message.
         *
         * @param n the number
         */
        @Tag("Number")
        public record Number(int n) implements MpMessage {}

        @Override
        public void run() {
            Tid main = MpProcess.self();
            MpProcess.Handle[] clients = new MpProcess.Handle[4];
            for (int i = 0; i < 4; i++) {
                int n = i;
                clients[i] = MpProcess.spawn("client" + i,
                        () -> Channel.send(CommunicationModel.P2P, main, new Number(n)));
            }
            for (int i = 0; i < 4; i++) {
                Channel.recv(CommunicationModel.P2P);
            }
            for (MpProcess.Handle client : clients) {
                client.await();
            }
        }

        @Override
        public String programName() {
            return "orders";
        }

        @Override
        public String size() {
            return "4";
        }

        @Override
        public CommunicationModel model() {
            return CommunicationModel.P2P;
        }

        @Override
        public List<String> rolesInSpawnOrder() {
            return List.of("client0", "client1", "client2", "client3");
        }
    }

    /** A thread that JMC does not control runs all the time. */
    public static final class Program extends Orders {

        /** Starts the thread. */
        public Program() {
            Thread library = new Thread(Program::sleep, "library");
            library.setDaemon(true);
            library.start();
        }

        private static void sleep() {
            while (true) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    /** Notes a limit in the worker JVMs only, in every execution until there is a result of item 0. */
    public static final class Noting extends Orders {

        @Override
        public void run() {
            String command = System.getProperty("sun.java.command");
            if (command.contains("--worker")
                    && !Files.exists(Path.of(command.split("--worker ")[1].split(" ")[0], "item-0.json"))) {
                CheckLimits.note("noted by a worker");
            }
            super.run();
        }
    }

    private static final String LIMIT =
            "limit:      a thread that JMC does not control could still run at the end of the check (java.lang.Thread"
                    + " \"library\"";

    private static J8Launch.Out launch(String vouched, String... options) throws Exception {
        return J8Launch.launch(List.of("-Djmc.threads.vouched=" + vouched), Program.class.getName(), false, options);
    }

    @Test
    void inOneJvmTheResultNamesTheThread() throws Exception {
        J8Launch.Out out = launch("library");
        assertEquals(0, out.exit(), out.text());
        assertTrue(out.text().contains(LIMIT), out.text());

        out = launch("other");
        assertEquals(1, out.exit(), out.text());
        assertTrue(out.text().contains("still runs at the end of the check"), out.text());
    }

    /** The root comes to the end of the search before there is anything to split. */
    @Test
    void aRunThatIsNotSplitNamesTheThread() throws Exception {
        J8Launch.Out out = launch("library", "--split", "2", "--k", "1000");
        assertEquals(0, out.exit(), out.text());
        assertTrue(out.text().contains(LIMIT), out.text());
    }

    @Test
    void aWorkerRefusesTheThread() throws Exception {
        J8Launch.Out out = launch("library", "--split", "2", "--k", "2");
        assertEquals(1, out.exit(), out.text());
        StringBuilder logs = new StringBuilder();
        try (Stream<Path> files = Files.walk(out.runDir())) {
            for (Path log : files.filter(f -> f.getFileName().toString().matches("worker-.*\\.log")).toList()) {
                logs.append(Files.readString(log));
            }
        }
        assertTrue(logs.toString().contains("still runs at the end of the check"), out.text() + logs);
    }

    private static long limits(Class<?> program, String workers, String... jvm) throws Exception {
        J8Launch.Out out = J8Launch.launch(List.of(jvm), program.getName(), false, "--split", workers, "--k", "2");
        assertEquals(0, out.exit(), out.text());
        long lines = out.text().lines().filter(l -> l.startsWith("limit:")).count();
        assertEquals(lines, out.text().lines().filter(l -> l.equals("limit:      noted by a worker")).count(), out.text());
        return lines;
    }

    /** The result names a limit that only workers have noted, once; and says nothing of limits if there is none. */
    @Test
    void aLimitOfAWorkerIsInTheResult() throws Exception {
        assertEquals(1, limits(Noting.class, "2"));
        assertEquals(0, limits(Orders.class, "2"));
    }

    /** The only worker dies after its first result; the one that takes its place notes nothing. */
    @Test
    void aLimitOfAWorkerThatDiedIsInTheResult() throws Exception {
        assertEquals(1, limits(Noting.class, "1", "-Djmc.split.fault=die-after:0:0"));
    }
}
