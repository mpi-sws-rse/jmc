package org.mpi_sws.jmc.mp.j8s;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;

/**
 * J8S round 02 (tester): a worker wrapper for risk 16 ("a worker given a different spec file"). Before it
 * starts the real worker, it turns the last line end of the specification file named on its command line (the
 * file run.json names) into CRLF, which the reader accepts, so the worker's SHA-256 differs from the coordinator's; then it runs the worker and
 * exits with its status.
 *
 * <p>Usage: {@code J8SpecTamperWorker <specFile> <worker command...>}.
 */
public final class J8SpecTamperWorker {

    private J8SpecTamperWorker() {}

    public static void main(String[] args) throws Exception {
        Path spec = Path.of(args[0]);
        byte[] b = Files.readAllBytes(spec);
        if (b.length == 0 || b[b.length - 1] != '\n') {
            throw new IllegalStateException(spec + " does not end with a line end");
        }
        // The last line end becomes CRLF: still a valid file, with another SHA-256. Every worker runs this
        // wrapper; once a CRLF is there the file differs already.
        if (b.length < 2 || b[b.length - 2] != '\r') {
            byte[] t = Arrays.copyOf(b, b.length + 1);
            t[b.length - 1] = '\r';
            t[b.length] = '\n';
            // Written aside and renamed: another worker's wrapper may read the file at the same time, and must
            // see either the old or the new content whole, never a truncated file.
            Path tmp = spec.resolveSibling(spec.getFileName() + "." + ProcessHandle.current().pid() + ".tmp");
            Files.write(tmp, t);
            Files.move(tmp, spec, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        List<String> cmd = Arrays.asList(args).subList(1, args.length);
        Process child = new ProcessBuilder(cmd).inheritIO().start();
        Runtime.getRuntime().addShutdownHook(new Thread(child::destroyForcibly));
        System.exit(child.waitFor());
    }
}
