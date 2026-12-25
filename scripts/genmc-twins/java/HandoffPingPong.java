import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Stand-alone two-way hand-off between task threads and a scheduler thread with the primitives of
 * JMC's runtime: a task enables the scheduler with {@code LinkedBlockingQueue.put} (the scheduler
 * waits in {@code take}), and the scheduler resumes a task with {@code CompletableFuture.complete}
 * (the task waits in {@code get} on a future it created before enabling the scheduler, as {@code
 * TaskManager.pause} does). Nothing of JMC is used.
 *
 * <p>Modes: {@code same} (one task; every decision resumes the task that yielded) and {@code
 * change} (two tasks; every decision resumes the other one). One round trip is one decision:
 * enable, wake, decide, resume. The run makes {@code warmup} round trips, then {@code rounds}
 * measured ones, and prints one line: nanoseconds per round trip (the scheduler thread's wall time
 * between the first and the last measured wake-up, divided by the round trips between them) and
 * the two halves as JMC's region profiler measures them, with the same clock reads: from the stamp
 * before {@code put} to the scheduler's return from {@code take}, and from the stamp before {@code
 * complete} to the resumed task's return from {@code get}. With {@code nostamp} as fourth argument
 * no stamp is taken and only the round trip is printed.
 *
 * <p>Usage: {@code java HandoffPingPong <same|change> <warmup> <rounds> [nostamp]}; pin it with
 * {@code taskset}.
 */
public final class HandoffPingPong {

    /** The scheduler's queue. */
    private static final LinkedBlockingQueue<Boolean> QUEUE = new LinkedBlockingQueue<>();

    /** Clock value before the last {@code put}. */
    private static volatile long yieldStamp;
    /** Task that last enabled the scheduler. */
    private static volatile int yielder;
    /** Clock value before the last {@code complete}. */
    private static volatile long decisionStamp;
    /** Set when the run is over; the resumed task then ends. */
    private static volatile boolean done;
    /** Whether stamps are taken. */
    private static boolean stamps = true;

    private HandoffPingPong() {}

    /** One task thread: waits for its turn, then yields to the scheduler. */
    private static final class Task extends Thread {
        /** The task's index. */
        private final int index;
        /** The future the task waits on next. */
        private volatile CompletableFuture<Object> future = new CompletableFuture<>();
        /** Sum of the resume halves charged to this task. */
        private long resumeSum;
        /** Number of resume halves charged to this task. */
        private long resumes;
        /** Whether the measured part has begun for this task. */
        private volatile boolean measuring;

        Task(int index) {
            this.index = index;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                while (true) {
                    future.get();
                    if (stamps) {
                        long now = System.nanoTime();
                        if (measuring) {
                            resumeSum += now - decisionStamp;
                            resumes++;
                        }
                    }
                    if (done) {
                        return;
                    }
                    // JMC's pause: a new future before the scheduler is enabled.
                    future = new CompletableFuture<>();
                    yielder = index;
                    if (stamps) {
                        yieldStamp = System.nanoTime();
                    }
                    QUEUE.put(Boolean.FALSE);
                }
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Runs the hand-off.
     *
     * @param args mode, warm-up round trips, measured round trips, optionally {@code nostamp}
     * @throws Exception if a thread is interrupted
     */
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        long warmup = Long.parseLong(args[1]);
        long rounds = Long.parseLong(args[2]);
        stamps = !(args.length > 3 && args[3].equals("nostamp"));
        int n = mode.equals("change") ? 2 : 1;
        Task[] tasks = new Task[n];
        for (int i = 0; i < n; i++) {
            tasks[i] = new Task(i);
            tasks[i].start();
        }
        long yieldSum = 0;
        long yields = 0;
        long t0 = 0;
        long decisions = 0;
        // The first decision resumes task 0.
        Task next = tasks[0];
        decisionStamp = System.nanoTime();
        next.future.complete(null);
        while (true) {
            QUEUE.take();
            long now = System.nanoTime();
            decisions++;
            if (decisions == warmup) {
                t0 = now;
                for (Task t : tasks) {
                    t.measuring = true;
                }
            } else if (decisions > warmup && stamps) {
                yieldSum += now - yieldStamp;
                yields++;
            }
            if (decisions == warmup + rounds) {
                long wall = now - t0;
                for (Task t : tasks) {
                    t.measuring = false;
                }
                done = true;
                Task last = tasks[n == 1 ? 0 : (yielder + 1) % n];
                last.future.complete(null);
                for (Task t : tasks) {
                    if (t != last) {
                        t.future.complete(null);
                    }
                }
                for (Task t : tasks) {
                    t.join();
                }
                long resumeSum = 0;
                long resumes = 0;
                for (Task t : tasks) {
                    resumeSum += t.resumeSum;
                    resumes += t.resumes;
                }
                StringBuilder sb = new StringBuilder();
                sb.append("mode=").append(mode)
                        .append(" stamps=").append(stamps)
                        .append(" warmup=").append(warmup)
                        .append(" rounds=").append(rounds)
                        .append(" ns_per_round_trip=")
                        .append(String.format("%.1f", (double) wall / rounds));
                if (stamps) {
                    sb.append(" yield_half_ns=")
                            .append(String.format("%.1f", (double) yieldSum / yields))
                            .append(" resume_half_ns=")
                            .append(String.format("%.1f", (double) resumeSum / resumes))
                            .append(" yields=").append(yields)
                            .append(" resumes=").append(resumes);
                }
                sb.append(" java=").append(System.getProperty("java.version"));
                System.out.println(sb);
                return;
            }
            next = tasks[n == 1 ? 0 : (yielder + 1) % n];
            if (stamps) {
                decisionStamp = System.nanoTime();
            }
            next.future.complete(null);
        }
    }
}
