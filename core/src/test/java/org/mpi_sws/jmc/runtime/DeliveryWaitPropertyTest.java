package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The system property {@code jmc.reset.deliveryWaitMillis} sets the limit of the reset's bounded
 * wait when the runtime is loaded, with the default 1000 ms, and is read only then.
 *
 * <p>Each case runs {@link Child} in a fresh JVM, since the property is read once per JVM. The
 * child prints the limit, sets the property to another value, and prints the limit again; a limit
 * read once does not change.
 */
class DeliveryWaitPropertyTest {

    /** Bound of one child JVM, in seconds. */
    private static final long CHILD_SECONDS = 30L;

    /** The value the child sets the property to after the runtime is loaded. */
    static final String LATER = "7";

    /** The program of the child JVM. */
    static final class Child {
        /** Not instantiated. */
        private Child() {}

        /**
         * Prints {@code "limit <v>, after setting the property: <w>"}, with -1 for a runtime
         * without the bounded wait.
         *
         * @param args unused
         */
        public static void main(String[] args) {
            long first = DeliveryWait.limit();
            System.setProperty(DeliveryWait.PROPERTY, LATER);
            long second = DeliveryWait.limit();
            System.out.println("RESULT limit " + first + ", after setting the property: "
                    + second);
            System.exit(0);
        }
    }

    /**
     * Runs {@link Child} with the property set to {@code value}, or unset for {@code null}.
     *
     * @param value the property value, or {@code null}
     * @return the child's result line, or a description of how it failed
     * @throws Exception if the child cannot be started or its output read
     */
    private static String runChild(String value) throws Exception {
        File out = Files.createTempFile("delivery-wait-property", ".log").toFile();
        out.deleteOnExit();
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        if (value != null) {
            cmd.add("-D" + DeliveryWait.PROPERTY + "=" + value);
        }
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(Child.class.getName());
        Process child = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out)
                .start();
        if (!child.waitFor(CHILD_SECONDS, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            return "child did not end within " + CHILD_SECONDS + " s";
        }
        List<String> lines = Files.readAllLines(out.toPath());
        for (String line : lines) {
            if (line.startsWith("RESULT ")) {
                return line.substring("RESULT ".length());
            }
        }
        return "exit " + child.exitValue() + ", no result; last lines: "
                + lines.subList(Math.max(0, lines.size() - 10), lines.size());
    }

    /**
     * Unset gives 1000; 250 gives 250; 0 gives 0 (no wait); a value that is not a number gives
     * the default 1000; setting the property after the runtime is loaded changes nothing.
     *
     * @throws Exception if a child cannot be started or its output read
     */
    @Test
    @Timeout(180)
    void propertySetsTheLimitOnceWithDefault1000() throws Exception {
        String observed = "unset: " + runChild(null)
                + "\n250: " + runChild("250")
                + "\n0: " + runChild("0")
                + "\nabc: " + runChild("abc");
        assertEquals("unset: limit 1000, after setting the property: 1000"
                        + "\n250: limit 250, after setting the property: 250"
                        + "\n0: limit 0, after setting the property: 0"
                        + "\nabc: limit 1000, after setting the property: 1000",
                observed, "the limit read from " + DeliveryWait.PROPERTY + " at class loading");
    }

    /**
     * Values above one hour count as one hour: the cap itself stays, one above it and {@code
     * Long.MAX_VALUE} give the cap; a number too large for a {@code long} is not a number and
     * gives the default 1000.
     *
     * @throws Exception if a child cannot be started or its output read
     */
    @Test
    @Timeout(180)
    void propertyAboveOneHourGivesOneHour() throws Exception {
        String max = String.valueOf(Long.MAX_VALUE);
        String observed = "3600000: " + runChild("3600000")
                + "\n3600001: " + runChild("3600001")
                + "\nmax: " + runChild(max)
                + "\nmax+1: " + runChild("9223372036854775808");
        assertEquals("3600000: limit 3600000, after setting the property: 3600000"
                        + "\n3600001: limit 3600000, after setting the property: 3600000"
                        + "\nmax: limit 3600000, after setting the property: 3600000"
                        + "\nmax+1: limit 1000, after setting the property: 1000",
                observed, "the limit read from " + DeliveryWait.PROPERTY + " is capped at "
                        + DeliveryWait.CAP_MS + " ms");
    }

    /**
     * The setter caps as the property does: {@code Long.MAX_VALUE} and one above the cap give the
     * cap, the cap itself stays. Runs in this JVM and restores the limit.
     */
    @Test
    @Timeout(60)
    void setterAboveOneHourGivesOneHour() {
        long previous = DeliveryWait.setLimit(Long.MAX_VALUE);
        String observed;
        try {
            observed = "max: " + DeliveryWait.limit();
            DeliveryWait.setLimit(DeliveryWait.CAP_MS + 1);
            observed += ", cap+1: " + DeliveryWait.limit();
            DeliveryWait.setLimit(DeliveryWait.CAP_MS);
            observed += ", cap: " + DeliveryWait.limit();
        } finally {
            DeliveryWait.restore(previous);
        }
        assertEquals("max: 3600000, cap+1: 3600000, cap: 3600000", observed,
                "setDeliveryWaitMillis above one hour");
    }

    /**
     * A negative value does not give a negative limit: the child starts and the limit it reports
     * is not negative.
     *
     * @throws Exception if the child cannot be started or its output read
     */
    @Test
    @Timeout(60)
    void negativePropertyGivesNoNegativeLimit() throws Exception {
        String result = runChild("-5");
        String prefix = "limit ";
        String described = result;
        if (result.startsWith(prefix)) {
            String number = result.substring(prefix.length(), result.indexOf(','));
            described = "limit not negative: " + (Long.parseLong(number) >= 0);
        }
        assertEquals("limit not negative: true", described, "property -5; child said " + result);
    }
}
