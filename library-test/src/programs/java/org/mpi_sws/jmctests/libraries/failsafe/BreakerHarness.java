package org.mpi_sws.jmctests.libraries.failsafe;

import dev.failsafe.CircuitBreaker;
import org.mpi_sws.jmctests.libraries.Program;
import org.mpi_sws.jmctests.libraries.Outcomes;

/**
 * failsafe issue 408, case 2. A failure and a success are recorded concurrently on a half-open
 * breaker with default thresholds. Both serial orders end open ({@link Serial}), and the issue asks for
 * this end. {@link HalfOpenMustOpen} checks it; it is stricter than a promise of the documentation, because
 * it does not allow that a late result is dropped. {@link ClosedAfterOpen} allows that.
 */
public final class BreakerHarness {
    private BreakerHarness() {}

    /** A control without an assertion: records only the outcome, to compare it with the serial orders. */
    public static class HalfOpen implements Program {
        public void run() throws Exception {
            CircuitBreaker<Object> breaker = CircuitBreaker.ofDefaults();
            breaker.halfOpen();
            Thread failure = new Thread(() -> breaker.recordFailure());
            Thread success = new Thread(() -> breaker.recordSuccess());
            failure.start();
            success.start();
            failure.join();
            success.join();
            Outcomes.add(breaker.getState());
            verify(breaker);
        }

        void verify(CircuitBreaker<Object> breaker) {}
    }

    /** As above; the issue states that the breaker must end open. */
    public static final class HalfOpenMustOpen extends HalfOpen {
        @Override
        void verify(CircuitBreaker<Object> breaker) {
            if (!breaker.isOpen()) {
                throw new AssertionError("breaker ended " + breaker.getState());
            }
        }
    }

    /**
     * The failure opens the breaker and the success then closes it again, before any delay has
     * passed. Unlike {@link HalfOpenMustOpen} this allows a late result to be dropped: a breaker
     * that the success closed first may stay closed.
     */
    public static final class ClosedAfterOpen implements Program {
        public void run() throws Exception {
            // With a lock of its own: trust does not see the calls of an object of the JDK.
            StringBuilder log = new StringBuilder();
            CircuitBreaker<Object> breaker =
                    CircuitBreaker.builder()
                            .onOpen(e -> append(log, "open "))
                            .onClose(e -> append(log, "close "))
                            .build();
            breaker.halfOpen();
            Thread failure = new Thread(() -> breaker.recordFailure());
            Thread success = new Thread(() -> breaker.recordSuccess());
            failure.start();
            success.start();
            failure.join();
            success.join();
            Outcomes.add(log.toString() + breaker.getState());
            if (breaker.isClosed() && log.toString().contains("open")) {
                throw new AssertionError("closed again after a failure had opened it");
            }
        }
    }

    private static void append(StringBuilder log, String text) {
        synchronized (log) {
            log.append(text);
        }
    }

    /** The two serial orders, run on one thread. */
    public static final class Serial implements Program {
        public void run() {
            CircuitBreaker<Object> fs = CircuitBreaker.ofDefaults();
            fs.halfOpen();
            fs.recordFailure();
            fs.recordSuccess();
            CircuitBreaker<Object> sf = CircuitBreaker.ofDefaults();
            sf.halfOpen();
            sf.recordSuccess();
            sf.recordFailure();
            Outcomes.add(fs.getState() + " " + sf.getState());
        }
    }
}
