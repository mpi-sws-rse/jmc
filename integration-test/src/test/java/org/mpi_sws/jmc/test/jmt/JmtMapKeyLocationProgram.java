package org.mpi_sws.jmc.test.jmt;

/**
 * Programs of two threads on maps whose operations are reported as accesses to the value the
 * map holds for a key ({@link JmtHandRaisedMap}). Each thread writes its own field, calls a
 * map, then reads the field of the other thread. If the two calls are ordered, the later
 * thread reads 1; if they are not, both can read 0, which no interleaving gives.
 */
public class JmtMapKeyLocationProgram {
    private JmtHandRaisedMap map;
    private JmtHandRaisedMap other;
    private int ofFirst;
    private int ofSecond;
    private int readByFirst = -1;
    private int readBySecond = -1;
    private String gotByFirst;
    private String gotBySecond;

    /** A call of a map by one of the two threads; returns what the call returned. */
    public interface Call {
        /** Calls one of the two maps once and returns what the call returned. */
        String on(JmtHandRaisedMap map, JmtHandRaisedMap other);
    }

    private void run(Call first, Call second) {
        map = new JmtHandRaisedMap();
        other = new JmtHandRaisedMap();
        Thread a =
                new Thread(
                        () -> {
                            ofFirst = 1;
                            gotByFirst = first.on(map, other);
                            readByFirst = ofSecond;
                        });
        Thread b =
                new Thread(
                        () -> {
                            ofSecond = 1;
                            gotBySecond = second.on(map, other);
                            readBySecond = ofFirst;
                        });
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The two calls access different locations: different keys, or the same key of two maps.
     *
     * @throws AssertionError with the text "both read 0" if both threads read 0; Java allows
     *     this execution, so a check has to report it
     */
    public void notOrdered(Call first, Call second) {
        run(first, second);
        if (readByFirst == 0 && readBySecond == 0) {
            throw new AssertionError("both read 0");
        }
    }

    /**
     * The two calls write the same key of one map and return the value it had.
     *
     * @throws AssertionError if not exactly one thread got the value of the other, or if the
     *     thread that got it read 0 from the field the other wrote before its call
     */
    public void ordered(Call first, Call second) {
        run(first, second);
        if ((gotByFirst == null) == (gotBySecond == null)) {
            throw new AssertionError("same key: got " + gotByFirst + " and " + gotBySecond);
        }
        if (gotByFirst != null && readByFirst != 1) {
            throw new AssertionError("same key: the first got the value and read " + readByFirst);
        }
        if (gotBySecond != null && readBySecond != 1) {
            throw new AssertionError("same key: the second got the value and read " + readBySecond);
        }
    }

    /**
     * The first thread puts a value, the second gets the key.
     *
     * @throws AssertionError if the second got the value and read 0 from the field the first
     *     wrote before its put, or got a value that was never put
     */
    public void putAndGet() {
        run((m, o) -> m.put("k", "a"), (m, o) -> m.get("k"));
        if (gotBySecond != null && !gotBySecond.equals("a")) {
            throw new AssertionError("got " + gotBySecond);
        }
        if (gotBySecond != null && readBySecond != 1) {
            throw new AssertionError("the get saw the put and read " + readBySecond);
        }
    }

    /**
     * Two puts on one key, as in {@link #ordered}; both orders are executions.
     *
     * @param failIfFirstIsLater which of the two orders is taken as the failure
     * @throws AssertionError with the text "the first put was the later one" if that order is
     *     asked for and the first thread got the value of the second; with "the second put
     *     was the later one" in the other case
     */
    public void whichPutIsLater(boolean failIfFirstIsLater) {
        run((m, o) -> m.put("k", "a"), (m, o) -> m.put("k", "b"));
        if (failIfFirstIsLater && gotByFirst != null) {
            throw new AssertionError("the first put was the later one");
        }
        if (!failIfFirstIsLater && gotBySecond != null) {
            throw new AssertionError("the second put was the later one");
        }
    }

    /**
     * A put and a get of one key, as in {@link #putAndGet}; the get can see the put or miss
     * it.
     *
     * @param failIfSeen which of the two results is taken as the failure
     * @throws AssertionError with the text "the get saw the put" if that is asked for and the
     *     get returned the value; with "the get missed the put" in the other case
     */
    public void whetherTheGetSeesThePut(boolean failIfSeen) {
        run((m, o) -> m.put("k", "a"), (m, o) -> m.get("k"));
        if (failIfSeen && "a".equals(gotBySecond)) {
            throw new AssertionError("the get saw the put");
        }
        if (!failIfSeen && gotBySecond == null) {
            throw new AssertionError("the get missed the put");
        }
    }

    /**
     * Main reads a key of a new map, puts it, and reads it again.
     *
     * @throws AssertionError if the key is not absent first or does not have the value after
     */
    public void absentThenPresent() {
        JmtHandRaisedMap fresh = new JmtHandRaisedMap();
        String before = fresh.get("k");
        String replaced = fresh.put("k", "a");
        String kept = fresh.putIfAbsent("k", "b");
        String after = fresh.get("k");
        if (before != null || replaced != null || !"a".equals(kept) || !"a".equals(after)) {
            throw new AssertionError(
                    "one thread: " + before + ", " + replaced + ", " + kept + ", " + after);
        }
        notOrdered((m, o) -> m.get("x"), (m, o) -> m.get("y"));
    }
}
