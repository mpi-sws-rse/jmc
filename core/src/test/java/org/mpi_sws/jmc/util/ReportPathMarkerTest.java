package org.mpi_sws.jmc.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The report directory's clean-up ({@link FileUtil#ensureReportPath}): a directory JMC created carries
 * {@link FileUtil#REPORT_MARKER} and is cleaned at the start of a run; a non-empty directory without the marker is
 * refused, its files kept, unless the caller asks for it to be wiped; an absent or empty directory is created and
 * marked. Inside a marked directory exactly what was deleted before is deleted: plain files and empty directories,
 * not a non-empty subdirectory.
 */
class ReportPathMarkerTest {

    private static Path fresh(String name) throws Exception {
        Path d = Path.of("build/test-results/report-marker").resolve(name + "-" + System.nanoTime());
        Files.createDirectories(d.getParent());
        return d;
    }

    @Test
    void absentOrEmpty_createdAndMarked() throws Exception {
        Path absent = fresh("absent");
        FileUtil.ensureReportPath(absent.toString(), false);
        assertTrue(Files.isRegularFile(absent.resolve(FileUtil.REPORT_MARKER)));
        Path empty = fresh("empty");
        Files.createDirectories(empty);
        assertNull(FileUtil.reportPathRefusal(empty.toString(), false));
        FileUtil.ensureReportPath(empty.toString(), false);
        assertTrue(Files.isRegularFile(empty.resolve(FileUtil.REPORT_MARKER)));
    }

    @Test
    void marked_cleanedAsBefore_markerKept() throws Exception {
        Path d = fresh("marked");
        FileUtil.ensureReportPath(d.toString(), false);
        Files.writeString(d.resolve("old-report.json"), "{}");
        Files.createDirectories(d.resolve("empty-dir"));
        Files.createDirectories(d.resolve("split-old"));
        Files.writeString(d.resolve("split-old").resolve("run.json"), "{}");
        FileUtil.ensureReportPath(d.toString(), false);
        assertFalse(Files.exists(d.resolve("old-report.json")), "a plain file is deleted");
        assertFalse(Files.exists(d.resolve("empty-dir")), "an empty directory is deleted");
        assertTrue(Files.exists(d.resolve("split-old").resolve("run.json")),
                "a non-empty directory is kept, as before");
        assertTrue(Files.isRegularFile(d.resolve(FileUtil.REPORT_MARKER)), "the marker stays");
    }

    @Test
    void unmarkedNonEmpty_refused_filesKept() throws Exception {
        Path d = fresh("unmarked");
        Files.createDirectories(d);
        Files.writeString(d.resolve("notes.txt"), "the user's file");
        String refusal = FileUtil.reportPathRefusal(d.toString(), false);
        assertNotNull(refusal);
        assertTrue(refusal.contains(FileUtil.REPORT_MARKER) && refusal.contains(d.toString())
                && refusal.contains("--wipe-report-dir"), refusal);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> FileUtil.ensureReportPath(d.toString(), false));
        assertEquals(refusal, e.getMessage());
        assertEquals("the user's file", Files.readString(d.resolve("notes.txt")));
        assertFalse(Files.exists(d.resolve(FileUtil.REPORT_MARKER)));
    }

    @Test
    void unmarkedNonEmpty_wiped_whenAsked() throws Exception {
        Path d = fresh("wiped");
        Files.createDirectories(d);
        Files.writeString(d.resolve("notes.txt"), "the user's file");
        assertNull(FileUtil.reportPathRefusal(d.toString(), true));
        FileUtil.ensureReportPath(d.toString(), true);
        assertFalse(Files.exists(d.resolve("notes.txt")));
        assertTrue(Files.isRegularFile(d.resolve(FileUtil.REPORT_MARKER)));
    }
}
