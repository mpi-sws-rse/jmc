package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.util.FileUtil;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A configuration a program builds itself keeps the report directory's clean-up it always had: by default a
 * non-empty directory without JMC's marker is cleaned (and marked), not refused; refusing is the command-line
 * launcher's default. Checked on an unmarked directory holding a stale file.
 */
class ReportPathDefaultTest {

    @Test
    void builtConfiguration_cleansAnUnmarkedDirectory_byDefault() throws Exception {
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder().numIterations(1).build();
        assertTrue(config.getWipeReportPath(), "a built configuration cleans by default");
        Path d = Path.of("build/test-results/report-default").resolve("stale-" + System.nanoTime());
        Files.createDirectories(d);
        Files.writeString(d.resolve("stale.txt"), "from an earlier run");
        new JmcModelCheckerReport(d.toString()).setupReportPath(config.getWipeReportPath());
        assertFalse(Files.exists(d.resolve("stale.txt")), "cleaned");
        assertTrue(Files.isRegularFile(d.resolve(FileUtil.REPORT_MARKER)), "marked");
    }
}
