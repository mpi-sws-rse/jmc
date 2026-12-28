package org.mpi_sws.jmc.agent;

import java.io.File;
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
 * Lists the transformer's output hash for every class file under some roots. Run in a child JVM
 * whose class path starts with the agent jar to be measured; it uses only API that the reference
 * agent also has (the {@link PremainInstrumentor} constructor and {@code transform}), so the same
 * class can measure the reference build and the change.
 *
 * <p>Arguments: the agent argument string, the output file, then the roots. Output lines: {@code
 * <binary name> <sha256 of input> <sha256 of output | NULL | THREW:class>}, sorted by root order
 * and binary name. Classes whose binary name starts with a prefix in the system property {@value
 * #EXCLUDE_PROPERTY} (semicolon-separated) are skipped.
 */
public final class TransformHashLister {

    /** System property with the binary-name prefixes to skip. */
    static final String EXCLUDE_PROPERTY = "jmc.corpus.exclude";

    /** Not instantiable. */
    private TransformHashLister() {}

    /**
     * Whether a class is skipped.
     *
     * @param bin its binary name
     * @return {@code true} if it starts with an excluded prefix
     */
    private static boolean excluded(String bin) {
        for (String p : System.getProperty(EXCLUDE_PROPERTY, "").split(";")) {
            if (!p.isEmpty() && bin.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Writes the list.
     *
     * @param args agent arguments, output file, roots
     * @throws Exception if reading or writing fails
     */
    public static void main(String[] args) throws Exception {
        PremainInstrumentor pi = new PremainInstrumentor(new AgentArgs(args[0]));
        List<String> lines = new ArrayList<>();
        for (int i = 2; i < args.length; i++) {
            Path root = Paths.get(args[i]);
            List<Path> classes;
            try (Stream<Path> walk = Files.walk(root)) {
                classes = walk.filter(p -> p.toString().endsWith(".class"))
                        .sorted((a, b) -> binary(root, a).compareTo(binary(root, b)))
                        .collect(Collectors.toList());
            }
            for (Path p : classes) {
                String bin = binary(root, p);
                if (excluded(bin)) {
                    continue;
                }
                byte[] in = Files.readAllBytes(p);
                String out;
                try {
                    byte[] o = pi.transform(null, bin.replace('.', '/'), null, null, in.clone());
                    out = o == null ? "NULL" : sha(o);
                } catch (Throwable t) {
                    out = "THREW:" + t.getClass().getName();
                }
                lines.add(bin + " " + sha(in) + " " + out);
            }
        }
        Files.write(Paths.get(args[1]), lines, StandardCharsets.UTF_8);
        System.out.println("LISTED=" + lines.size());
        System.exit(0);
    }

    /**
     * Binary name of a class file below a root.
     *
     * @param root the root
     * @param f the file
     * @return the binary name
     */
    private static String binary(Path root, Path f) {
        String rel = root.relativize(f).toString().replace(File.separatorChar, '/');
        return rel.substring(0, rel.length() - 6).replace('/', '.');
    }

    /**
     * Hex SHA-256.
     *
     * @param b bytes
     * @return the digest
     * @throws Exception if unavailable
     */
    private static String sha(byte[] b) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) {
            sb.append(String.format("%02x", x));
        }
        return sb.toString();
    }
}
