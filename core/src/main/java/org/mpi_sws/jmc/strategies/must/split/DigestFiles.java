package org.mpi_sws.jmc.strategies.must.split;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Sorted binary digest files of a split run in disk mode ({@code run.json} {@code "digests":"disk"}): the distinct
 * graph counts are computed by merging sorted files on disk instead of holding every digest in the coordinator.
 *
 * <p><b>Format.</b> A file is a sequence of records of {@link #RECORD} bytes: one byte {@code 0} (complete) or
 * {@code 1} (blocked), then the 32 bytes of the outcome digest. Records are strictly increasing in unsigned
 * lexicographic order, so a file holds each (kind, digest) once.
 *
 * <p><b>Memory.</b> A {@link Sorter} holds at most its chunk of records and spills sorted runs; a merge holds one
 * record per open file and opens at most {@link #FAN_IN} files at a time, merging in rounds.
 */
public final class DigestFiles {

    /** Bytes per record: the kind, then the SHA-256. */
    public static final int RECORD = 33;

    /** The most files one merge step opens. */
    static final int FAN_IN = 64;

    /** Records a {@link Sorter} holds before it spills a sorted run (about 66 MB of record bytes). */
    static final int CHUNK = 1 << 21;

    private DigestFiles() {}

    /**
     * The record of an outcome.
     *
     * @param blocked whether the graph is blocked
     * @param hex the digest, 64 lowercase hex digits
     * @return its record
     */
    static byte[] record(boolean blocked, String hex) {
        byte[] r = new byte[RECORD];
        r[0] = (byte) (blocked ? 1 : 0);
        System.arraycopy(HexFormat.of().parseHex(hex), 0, r, 1, 32);
        return r;
    }

    /**
     * The order-independent tally of a multiset of records: {@code [records, complete records, sum of record
     * values]}, where a record's value mixes all of its 33 bytes into a long ({@link #value}). Equal tallies of a
     * worker's file and of an outcome file say the two hold the same records: a changed byte of a record changes its
     * value unpredictably, and the per-kind count catches a changed kind as well.
     */
    static final int TALLY = 3;

    /** Adds a record to a tally (see {@link #TALLY}). */
    static void tally(byte[] r, long[] t) {
        t[0]++;
        if (r[0] == 0) {
            t[1]++;
        }
        t[2] += value(r);
    }

    /**
     * A record's value: its kind and its four eight-byte words of digest, each folded in through the SplitMix64
     * finaliser, so the value of a record depends non-linearly on every byte.
     */
    static long value(byte[] r) {
        long h = mix(r[0] + 0x9E3779B97F4A7C15L);
        for (int w = 0; w < 4; w++) {
            long x = 0;
            for (int i = 1 + 8 * w; i < 9 + 8 * w; i++) {
                x = x * 256 + (r[i] & 0xff);
            }
            h = mix(h ^ x);
        }
        return h;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Sorts records with bounded memory into one sorted file without repeats. */
    static final class Sorter {
        private final Path tmpDir;
        private final String prefix;
        private final int chunk;
        private final List<byte[]> buffer = new ArrayList<>();
        private final List<Path> runs = new ArrayList<>();

        /**
         * @param tmpDir where the sorted runs go (created if needed)
         * @param prefix the runs' file name prefix, unique to this sorter in {@code tmpDir}
         * @param chunk the records held before a run is spilled
         */
        Sorter(Path tmpDir, String prefix, int chunk) {
            this.tmpDir = tmpDir;
            this.prefix = prefix;
            this.chunk = chunk;
        }

        Sorter(Path tmpDir, String prefix) {
            this(tmpDir, prefix, CHUNK);
        }

        /** Adds a record. */
        void add(byte[] record) {
            buffer.add(record);
            if (buffer.size() >= chunk) {
                spill();
            }
        }

        private void spill() {
            Path run = tmpDir.resolve(prefix + ".run" + runs.size());
            try {
                Files.createDirectories(tmpDir);
                writeSorted(run);
                runs.add(run);
            } catch (IOException e) {
                deleteQuietly(List.of(run));
                deleteQuietly(runs);
                runs.clear();
                throw new UncheckedIOException("cannot spill a digest run in " + tmpDir, e);
            }
        }

        private void writeSorted(Path out) throws IOException {
            buffer.sort(Arrays::compareUnsigned);
            try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(out), 1 << 16)) {
                byte[] last = null;
                for (byte[] r : buffer) {
                    if (last == null || Arrays.compareUnsigned(last, r) != 0) {
                        o.write(r);
                    }
                    last = r;
                }
            }
            buffer.clear();
        }

        /**
         * Writes every record added, sorted and without repeats, to {@code out} (through a temporary file and an
         * atomic rename), merging the runs in rounds of at most {@link #FAN_IN} files, and deletes the runs. On a
         * failure the runs and the temporary file are deleted too.
         *
         * @param out the result file
         * @return the records written
         */
        long finish(Path out) {
            Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
            try {
                if (out.getParent() != null) {
                    Files.createDirectories(out.getParent());
                }
                if (runs.isEmpty()) {
                    writeSorted(tmp);
                } else {
                    if (!buffer.isEmpty()) {
                        spill();
                    }
                    mergeInRounds(runs, tmpDir, prefix + ".merge", tmp, null);
                }
                Files.move(tmp, out, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return Files.size(out) / RECORD;
            } catch (IOException | UncheckedIOException e) {
                deleteQuietly(List.of(tmp));
                throw e instanceof UncheckedIOException u ? u
                        : new UncheckedIOException("cannot write the digest file " + out, (IOException) e);
            } finally {
                deleteQuietly(runs);
                runs.clear();
                buffer.clear();
            }
        }
    }

    /** One open sorted file in a merge. */
    private static final class Head {
        final DataInputStream in;
        byte[] cur = new byte[RECORD];

        Head(Path p) throws IOException {
            in = new DataInputStream(new BufferedInputStream(Files.newInputStream(p), 1 << 16));
        }

        boolean next() throws IOException {
            try {
                in.readFully(cur);
                return true;
            } catch (EOFException e) {
                return false;
            }
        }
    }

    /**
     * Merges sorted files without repeats: into {@code out} if given, and counts the distinct records per kind.
     *
     * @param files at most {@link #FAN_IN} sorted files
     * @param out the merged file, or {@code null} to count only
     * @param counts {@code [complete, blocked]} incremented per distinct record, or {@code null}
     */
    private static void merge(List<Path> files, Path out, long[] counts) throws IOException {
        PriorityQueue<Head> q = new PriorityQueue<>((a, b) -> Arrays.compareUnsigned(a.cur, b.cur));
        List<Head> open = new ArrayList<>();
        try (OutputStream o = out == null ? OutputStream.nullOutputStream()
                : new BufferedOutputStream(Files.newOutputStream(out), 1 << 16)) {
            for (Path f : files) {
                Head h = new Head(f);
                open.add(h);
                if (h.next()) {
                    q.add(h);
                }
            }
            byte[] last = null;
            while (!q.isEmpty()) {
                Head h = q.poll();
                if (last == null || Arrays.compareUnsigned(last, h.cur) != 0) {
                    o.write(h.cur);
                    if (counts != null) {
                        counts[h.cur[0]]++;
                    }
                    last = h.cur.clone();
                }
                if (h.next()) {
                    q.add(h);
                }
            }
        } finally {
            for (Head h : open) {
                h.in.close();
            }
        }
    }

    /**
     * The distinct complete and blocked records over sorted files, merged in rounds of at most {@link #FAN_IN}
     * files; intermediate files go to {@code tmpDir} and are deleted.
     *
     * @param files the sorted files (not changed)
     * @param tmpDir where intermediate merges go
     * @return {@code [complete, blocked]}
     */
    static long[] countDistinct(List<Path> files, Path tmpDir) {
        try {
            long[] counts = new long[2];
            mergeInRounds(files, tmpDir, "merge", null, counts);
            return counts;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot merge the digest files in " + tmpDir, e);
        }
    }

    /**
     * Merges sorted files without repeats in rounds of at most {@link #FAN_IN} open files: intermediate files go to
     * {@code tmpDir} (named after {@code prefix}) and are deleted, also when a step fails. The given files are not
     * changed.
     *
     * @param files the sorted files
     * @param tmpDir where intermediate merges go (created if needed)
     * @param prefix the intermediate files' name prefix, unique to this merge in {@code tmpDir}
     * @param out the merged file, or {@code null} to count only
     * @param counts {@code [complete, blocked]} incremented per distinct record, or {@code null}
     */
    static void mergeInRounds(List<Path> files, Path tmpDir, String prefix, Path out, long[] counts)
            throws IOException {
        List<Path> made = new ArrayList<>();
        try {
            List<Path> level = new ArrayList<>(files);
            int round = 0;
            while (level.size() > FAN_IN) {
                Files.createDirectories(tmpDir);
                List<Path> next = new ArrayList<>();
                for (int i = 0; i < level.size(); i += FAN_IN) {
                    Path m = tmpDir.resolve(prefix + "-" + round + "-" + (i / FAN_IN) + ".bin");
                    made.add(m);
                    merge(level.subList(i, Math.min(level.size(), i + FAN_IN)), m, null);
                    next.add(m);
                }
                for (Path p : level) {
                    if (made.remove(p)) {
                        Files.deleteIfExists(p);
                    }
                }
                level = next;
                round++;
            }
            merge(level, out, counts);
        } finally {
            deleteQuietly(made);
        }
    }

    /** Deletes the files, ignoring failures (cleanup on a path that already failed). */
    static void deleteQuietly(List<Path> files) {
        for (Path p : files) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException | RuntimeException e) {
                // Best effort: the caller reports the original failure.
            }
        }
    }

    /**
     * Checks a worker's digest file: whole records, kinds 0 or 1, strictly increasing.
     *
     * @param file the file
     * @return its tally (see {@link #TALLY}), or {@code null} if the file is missing or malformed
     */
    static long[] scan(Path file) {
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            if (Files.size(file) % RECORD != 0) {
                return null;
            }
            byte[] cur = new byte[RECORD];
            byte[] last = null;
            long[] t = new long[TALLY];
            while (in.readNBytes(cur, 0, RECORD) == RECORD) {
                if ((cur[0] != 0 && cur[0] != 1) || (last != null && Arrays.compareUnsigned(last, cur) >= 0)) {
                    return null;
                }
                tally(cur, t);
                last = cur.clone();
            }
            return t;
        } catch (IOException e) {
            return null;
        }
    }
}
