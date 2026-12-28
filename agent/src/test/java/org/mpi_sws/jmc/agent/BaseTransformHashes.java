package org.mpi_sws.jmc.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Writes a list of the hashes of the transformer's outputs for a directory of classes; see {@link
 * ReferenceListsTool}.
 *
 * <p>It is meant to be compiled and run on its own against the <em>reference</em> agent (an agent
 * jar built from another version of JMC), so it uses only API that existed there: the
 * {@link PremainInstrumentor} constructor and {@code transform}. For every class file under the
 * input root, sorted by binary name, it writes {@code <binary name> <sha256 of input> <sha256 of
 * output>}, or {@code THREW:<class name>} in place of the output hash when the reference transform
 * threw. The agent arguments are the integration tests' scope, {@code
 * instrumentingPackages=org.mpi_sws.jmc.test}; the input root must also be on the class path, so
 * that frame computation can load the classes it merges.
 *
 * <p>Arguments: the input root (a {@code classes/java/main} directory) and the output file.
 */
public final class BaseTransformHashes {

    /** Not instantiable. */
    private BaseTransformHashes() {}

    /**
     * Writes the list.
     *
     * @param args input root and output file
     * @throws Exception if reading or writing fails
     */
    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]);
        Path outFile = Paths.get(args[1]);
        PremainInstrumentor pi = new PremainInstrumentor(
                new AgentArgs("instrumentingPackages=org.mpi_sws.jmc.test"));
        List<Path> classes;
        try (Stream<Path> walk = Files.walk(root)) {
            classes =
                    walk.filter(p -> p.toString().endsWith(".class"))
                            .sorted((a, b) -> binaryName(root, a).compareTo(binaryName(root, b)))
                            .collect(Collectors.toList());
        }
        List<String> lines = new ArrayList<>();
        lines.add("# binary-name sha256(input) sha256(output)|THREW:<class>;"
                + " produced by BaseTransformHashes");
        for (Path p : classes) {
            String binary = binaryName(root, p);
            byte[] in = Files.readAllBytes(p);
            String output;
            try {
                byte[] out = pi.transform(null, binary.replace('.', '/'), null, null, in);
                output = out == null ? "THREW:null" : sha256(out);
            } catch (Throwable t) {
                output = "THREW:" + t.getClass().getName();
            }
            lines.add(binary + " " + sha256(in) + " " + output);
        }
        Files.write(outFile, lines, StandardCharsets.UTF_8);
    }

    /**
     * Binary name of a class file below the root.
     *
     * @param root the root
     * @param file the class file
     * @return its binary name
     */
    private static String binaryName(Path root, Path file) {
        String rel = root.relativize(file).toString().replace(java.io.File.separatorChar, '/');
        return rel.substring(0, rel.length() - ".class".length()).replace('/', '.');
    }

    /**
     * Hex SHA-256 of bytes.
     *
     * @param bytes the bytes
     * @return the digest
     * @throws Exception if SHA-256 is unavailable
     */
    private static String sha256(byte[] bytes) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
