package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;

/**
 * With {@code debug(true)} the log names a message by its sender and its number. It does not ask the message
 * for its text, which is code of the program.
 */
@JmcIgnoreInstrumentation
public class MpDebugLogTest {

    @TempDir Path reports;

    /** How often a message was asked for its text. */
    private static final AtomicInteger ASKED = new AtomicInteger();

    static void asked() {
        ASKED.incrementAndGet();
    }

    /** A message that counts; the logger would swallow an exception. */
    record Counting(int number) implements MpMessage {
        @Override
        public String toString() {
            asked();
            return "message " + number;
        }
    }

    /** The checks have replaced the configuration of the loggers for the whole JVM. */
    @AfterEach
    void restoreTheLoggers() {
        ((LoggerContext) LogManager.getContext(false)).reconfigure();
    }

    /** The second message cannot be received first; must makes that alternative and drops it. */
    private static void twoMessagesInOrder() {
        MpProcess.Handle receiver =
                MpProcess.spawn(
                        "receiver",
                        () -> {
                            Channel.recv(CommunicationModel.P2P, m -> true);
                            Channel.recv(CommunicationModel.P2P, m -> true);
                        });
        MpProcess.Handle sender =
                MpProcess.spawn(
                        "sender",
                        () -> {
                            Channel.send(CommunicationModel.P2P, receiver.tid(), new Counting(1));
                            Channel.send(CommunicationModel.P2P, receiver.tid(), new Counting(2));
                        });
        sender.await();
        receiver.await();
    }

    @ParameterizedTest
    @ValueSource(strings = {"mp-random", "must"})
    void theTextOfAMessageIsNotAskedFor(String strategy) throws Exception {
        ASKED.set(0);
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(20)
                                .seed(1L)
                                .debug(true)
                                .reportPath(reports.toString())
                                .build());
        assertTimeoutPreemptively(
                Duration.ofSeconds(60),
                () ->
                        checker.check(
                                new JmcFunctionalTestTarget(
                                        "debug-log", MpDebugLogTest::twoMessagesInOrder)));
        assertEquals(0, ASKED.get(), "calls of toString()");
    }
}
