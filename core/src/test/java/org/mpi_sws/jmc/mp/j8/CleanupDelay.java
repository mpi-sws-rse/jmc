package org.mpi_sws.jmc.mp.j8;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * J8 cleanup-delay fixture, fault-free: sleeper chooses n = 3 - chooseIndex(3) (index 0 first: n = 3)
 * and receives n values; a and b send one each. With n = 3 the third receive blocks. The strategy then
 * ends the sleeper, whose finally sleeps {@code delayMillis} only when the body did not complete; the
 * iteration goes on when it has. Arguments: delayMillis, and optionally a file that gets one line for
 * each cleanup that has slept.
 */
public final class CleanupDelay implements Runnable {
    record V(int v) implements MpMessage {}

    private static final CommunicationModel M = CommunicationModel.P2P;
    private final long delayMillis;
    private final Path log;

    public CleanupDelay(String... args) {
        this.delayMillis = args.length > 0 ? Long.parseLong(args[0].trim()) : 0L;
        this.log = args.length > 1 ? Path.of(args[1].trim()) : null;
    }

    @Override
    public void run() {
        long delay = delayMillis;
        MpProcess.Handle sleeper = MpProcess.spawn("sleeper", () -> {
            boolean done = false;
            try {
                int n = 3 - Nondet.chooseIndex(3);
                for (int i = 0; i < n; i++) {
                    Channel.recv(M, V.class);
                }
                done = true;
            } finally {
                if (!done && delay > 0) {
                    try {
                        Thread.sleep(delay);
                        if (log != null) {
                            Files.writeString(log, "slept\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
            }
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(M, sleeper.tid(), new V(1)));
        MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(M, sleeper.tid(), new V(2)));
        a.await();
        b.await();
        sleeper.await();
    }
}
