package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * A split worker that fails logs the whole stack trace, not only the error's text, so that the failing frame is
 * known. Row A3Lock:fifo,3,1 at K 1, W 2 ({@link SplitItemMemoryTest}); fault {@code oom:3:0}: the worker that runs
 * item 3, attempt 0, throws an {@link OutOfMemoryError} from {@code SplitWorker.segmentDone} at the item's end, and
 * the item is retried once.
 *
 * <p>Expected in that worker's log ({@code worker-<id>.log}, the worker named by the set-aside marker
 * {@code retried-fail-3.0.json}): the reason line {@code worker <id>: java.lang.OutOfMemoryError: injected out of
 * memory in item 3}, then the trace: the error's line (or its {@code Caused by:} line, if the checker wrapped it)
 * followed by the frame line
 * {@code \tat org.mpi_sws.jmc.strategies.must.split.SplitWorker.segmentDone(SplitWorker.java:<line>)}.
 */
class SplitWorkerTraceTest {

    @Test
    void failingWorker_logsTheStackTrace() throws Exception {
        J8Launch.Out o = J8Step1Test.faulted("oom:3:0", 2);
        J8Step1Test.complete(o, "30 distinct complete, 0 distinct blocked; stack exhausted");
        Path marker = o.runDir().resolve("retried-fail-3.0.json");
        assertTrue(Files.exists(marker), o.text());
        JsonObject m = JsonParser.parseString(Files.readString(marker)).getAsJsonObject();
        int worker = m.get("worker").getAsInt();
        String log = Files.readString(o.runDir().resolve("worker-" + worker + ".log"), StandardCharsets.UTF_8);
        String error = "java.lang.OutOfMemoryError: injected out of memory in item 3";
        assertTrue(log.contains("worker " + worker + ": " + error), log);
        // The error's own line (or its "Caused by:" line, if the checker wrapped it), then its throwing frame.
        assertTrue(java.util.regex.Pattern.compile("(?m)^(Caused by: )?" + java.util.regex.Pattern.quote(error)
                + "\\R\\tat org\\.mpi_sws\\.jmc\\.strategies\\.must\\.split\\.SplitWorker\\.segmentDone"
                + "\\(SplitWorker\\.java:\\d+\\)$").matcher(log).find(), "no trace with the throwing frame:\n" + log);
    }
}
