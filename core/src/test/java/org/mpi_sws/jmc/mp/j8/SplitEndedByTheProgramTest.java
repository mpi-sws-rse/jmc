package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.util.List;

/** A main that ends the check itself, in the root of a split run or in a worker: the run is never complete. */
@Timeout(600)
class SplitEndedByTheProgramTest {

    /** Four clients send their numbers to main, which ends the check at the orders that the argument names. */
    public static final class Program implements MpProgram {

        /**
         * A message.
         *
         * @param n the number
         */
        @Tag("Number")
        public record Number(int n) implements MpMessage {}

        private final String end;

        /**
         * A program.
         *
         * @param args {@code always}, {@code never}, or the order of the numbers, such as {@code 3210}
         */
        public Program(String... args) {
            end = args[0];
        }

        @Override
        public void run() {
            Tid main = MpProcess.self();
            MpProcess.Handle[] clients = new MpProcess.Handle[4];
            for (int i = 0; i < 4; i++) {
                int n = i;
                clients[i] = MpProcess.spawn("client" + i,
                        () -> Channel.send(CommunicationModel.P2P, main, new Number(n)));
            }
            StringBuilder order = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                order.append(((Number) Channel.recv(CommunicationModel.P2P)).n());
            }
            for (MpProcess.Handle client : clients) {
                client.await();
            }
            if (end.equals("always") || end.contentEquals(order)) {
                throw HaltCheckerException.ok();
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

    private static J8Launch.Out launch(String end, String... options) throws Exception {
        J8Launch.Out out = J8Launch.launch(Program.class.getName() + ":" + end, false, options);
        return out;
    }

    /** A split run fails; a run in one JVM ends with 0 in the positional form, as at the end of its budget. */
    private static void isNotComplete(J8Launch.Out out, boolean split) {
        assertEquals(split ? 1 : 0, out.exit(), out.text());
        assertTrue(out.text().contains("incomplete: "), out.text());
        assertFalse(out.text().contains("stack exhausted"), out.text());
    }

    @Test
    void withoutAnEndTheRunIsComplete() throws Exception {
        assertEquals(0, launch("never", "--split", "2", "--k", "2").exit());
        assertEquals(0, launch("never").exit());
    }

    @Test
    void anEndInTheRoot() throws Exception {
        isNotComplete(launch("always", "--split", "2", "--k", "2"), true);
        isNotComplete(launch("always"), false);
    }

    @Test
    void anEndInOneExecution() throws Exception {
        for (String order : List.of("0123", "3210", "1230", "2301")) {
            isNotComplete(launch(order, "--split", "2", "--k", "2"), true);
        }
        isNotComplete(launch("3210"), false);
    }
}
