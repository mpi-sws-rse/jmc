package org.mpi_sws.jmc.mp.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;

/**
 * The launcher's exit status for a program that never ends: 3, incomplete, whatever main makes of its
 * halt; and 1 if a process has failed. Every case runs the launcher in a fresh JVM.
 */
class EventBoundExitCodesTest {

    /** A program that sends without end. */
    public static final class Endless implements Runnable {
        private final String where;

        /**
         * Creates the program.
         *
         * @param args {@code main} main sends; {@code swallows} main sends and catches every
         *     exception; {@code wraps} main sends and makes a failure of what it catches; {@code
         *     returns} main sends, catches its halt and returns while a process waits; {@code
         *     process} a process sends and main awaits it; {@code fails} main sends, but a process has
         *     failed before
         */
        public Endless(String... args) {
            this.where = args[0];
        }

        private static void send(Tid to) {
            Channel.send(CommunicationModel.P2P, to, new NamedExitCodesTest.Value(1));
        }

        @Override
        public void run() {
            Tid main = MpProcess.self();
            switch (where) {
                case "swallows" -> {
                    while (true) {
                        try {
                            send(main);
                        } catch (RuntimeException e) {
                            // goes on
                        }
                    }
                }
                case "wraps" -> {
                    try {
                        while (true) {
                            send(main);
                        }
                    } catch (RuntimeException e) {
                        throw new AssertionError(e);
                    }
                }
                case "returns" -> {
                    MpProcess.spawn("waits", () -> Channel.recv(CommunicationModel.P2P));
                    try {
                        while (true) {
                            send(main);
                        }
                    } catch (RuntimeException e) {
                        // main returns, and the process has not ended
                    }
                }
                case "process" -> MpProcess.spawn("endless", () -> {
                    while (true) {
                        send(main);
                    }
                }).await();
                case "fails" -> {
                    MpProcess.spawn("fails", () -> {
                        throw new IllegalStateException("of the process");
                    }).await();
                    while (true) {
                        send(main);
                    }
                }
                default -> {
                    while (true) {
                        send(main);
                    }
                }
            }
        }
    }

    private static NamedCliTest.Out count(String where, String strategy, String... more) throws Exception {
        Path d = NamedCliTest.freshDir("event-bound-" + where + "-" + strategy + more.length);
        List<String> args = new ArrayList<>(List.of("count", "--program", Endless.class.getName() + ":" + where,
                "--model", "p2p", "--strategy", strategy, "--seed", "1"));
        args.addAll(List.of(more));
        return NamedCliTest.launchIn(d, List.of("-Djmc.maxEvents=300"), args.toArray(new String[0]));
    }

    private static void incomplete(String strategy) throws Exception {
        for (String where : List.of("main", "swallows", "wraps", "returns", "process")) {
            NamedCliTest.Out out = count(where, strategy);
            assertEquals(3, out.exit(), where + "\n" + out.text());
            assertTrue(out.stdout().contains("The check is incomplete: an execution has more than 300 events"),
                    out.text());
        }
    }

    @Test
    void aProgramThatNeverEndsIsIncomplete_must() throws Exception {
        incomplete("must");
    }

    @Test
    void aProgramThatNeverEndsIsIncomplete_mpRandom() throws Exception {
        incomplete("mp-random");
    }

    @Test
    void aProgramThatNeverEndsIsIncompleteAlsoWhenSplit() throws Exception {
        NamedCliTest.Out out = count("main", "must", "--split", "2", "--k", "1");
        assertEquals(3, out.exit(), out.text());
    }

    @Test
    void aFailureOfAProcessBeforeStaysAViolation() throws Exception {
        for (String strategy : List.of("must", "mp-random")) {
            NamedCliTest.Out out = count("fails", strategy);
            assertEquals(1, out.exit(), out.text());
            assertTrue(out.stdout().contains("of the process"), out.text());
        }
    }
}
