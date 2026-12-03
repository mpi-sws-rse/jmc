package org.mpi_sws.jmc.mp.witness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The launcher's report directory: a non-empty directory that JMC did not create (no {@code .jmc-report} file) is
 * refused with exit 2 and a message naming the marker, the directory and the override, and its files are kept;
 * {@code --wipe-report-dir} runs there and marks it; a second run in the now marked directory needs no flag.
 */
class ReportDirLauncherTest {

    private static final String TINY = WitnessSupport.PKG + "WitnessTiny";

    @Test
    void unmarkedDirectory_refused_thenWipedOnRequest_thenReusable() throws Exception {
        Path cwd = WitnessSupport.fresh("report-dir-launcher");
        Path rep = cwd.resolve("rep");
        Files.createDirectories(rep);
        Files.writeString(rep.resolve("notes.txt"), "the user's file");
        WitnessSupport.Out refused = WitnessSupport.launch(cwd, TINY, "must", "0", "1", "rep", "-",
                WitnessSupport.TIMEOUT);
        assertEquals(2, refused.exit(), refused.text());
        assertTrue(refused.text().contains(".jmc-report") && refused.text().contains("rep")
                && refused.text().contains("--wipe-report-dir"), refused.text());
        assertTrue(Files.exists(rep.resolve("notes.txt")), "the user's file is kept");
        WitnessSupport.Out wiped = WitnessSupport.launch(cwd, TINY, "must", "0", "1", "rep", "-",
                WitnessSupport.TIMEOUT, "--wipe-report-dir");
        assertEquals(0, wiped.exit(), wiped.text());
        assertFalse(Files.exists(rep.resolve("notes.txt")), "wiped on request");
        assertTrue(Files.isRegularFile(rep.resolve(".jmc-report")), "marked");
        WitnessSupport.Out again = WitnessSupport.launch(cwd, TINY, "must", "0", "1", "rep", "-",
                WitnessSupport.TIMEOUT);
        assertEquals(0, again.exit(), again.text());
        WitnessSupport.Out named = WitnessSupport.launch(cwd, "count", "--program", TINY, "--report-dir", "rep");
        assertEquals(0, named.exit(), named.text());
        // The named form on a new unmarked directory: refused, then wiped on request.
        Path other = cwd.resolve("rep2");
        Files.createDirectories(other);
        Files.writeString(other.resolve("notes.txt"), "the user's file");
        WitnessSupport.Out namedRefused = WitnessSupport.launch(cwd, "count", "--program", TINY, "--report-dir",
                "rep2");
        assertEquals(2, namedRefused.exit(), namedRefused.text());
        assertTrue(namedRefused.text().contains("--wipe-report-dir"), namedRefused.text());
        assertTrue(Files.exists(other.resolve("notes.txt")), "the user's file is kept");
        WitnessSupport.Out namedWiped = WitnessSupport.launch(cwd, "count", "--program", TINY, "--report-dir", "rep2",
                "--wipe-report-dir");
        assertEquals(0, namedWiped.exit(), namedWiped.text());
        assertFalse(Files.exists(other.resolve("notes.txt")), "wiped on request");
    }

    /**
     * A new report directory that the run itself fills before the checker starts (a graph store nested in it) is
     * JMC's: marked at once, so the run is not refused; the nested store's directory survives the clean-up as before.
     */
    @Test
    void freshDirectory_withNestedGraphStore_runs() throws Exception {
        Path cwd = WitnessSupport.fresh("report-dir-nested-graphs");
        WitnessSupport.Out o = WitnessSupport.launch(cwd, TINY, "must", "0", "1", "rep", "export.jsonl",
                WitnessSupport.TIMEOUT, "--graphs", "rep/graphs/s.jsonl");
        assertEquals(0, o.exit(), o.text());
        assertTrue(Files.isRegularFile(cwd.resolve("rep").resolve(".jmc-report")), "marked");
        assertTrue(Files.isRegularFile(cwd.resolve("rep/graphs/s.jsonl")), "the nested store is written");
    }
}
