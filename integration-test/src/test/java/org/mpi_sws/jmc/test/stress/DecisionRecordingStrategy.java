package org.mpi_sws.jmc.test.stress;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.runtime.scheduling.ObjectValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

/**
 * A strategy that delegates every call to another strategy and records the sequence the scheduler
 * produces: each event passed to the strategy ({@code E <type> <task>}) and each result of {@code
 * nextTask} ({@code N <kind> <task> <value>}), merged in the order the calls are made, with the
 * iteration boundaries ({@code I <n>} at the start, {@code R <n>} at the reset). An exception of the
 * delegate is recorded ({@code EX}/{@code NX <class>}) and rethrown. The record is written to a
 * file when the strategy is torn down.
 *
 * <p>Only the append to the record is synchronised; the delegate is called exactly as the scheduler
 * calls this strategy. The record is not replayable and is used only to compare two runs of the
 * same program, seed and policy. Values are printed in a deterministic form: primitive values as
 * the number, boolean or string they hold, object values by their type and the class of the
 * wrapped object, message-passing values by their own string form (ids and messages).
 */
@JmcIgnoreInstrumentation
public final class DecisionRecordingStrategy implements SchedulingStrategy {

    /** The strategy the calls are delegated to. */
    private final SchedulingStrategy delegate;

    /** The file the record is written to at tear-down. */
    private final Path file;

    /** The record, one line per call. */
    private final List<String> lines = new ArrayList<>();

    /**
     * Creates a recording wrapper.
     *
     * @param delegate the strategy that makes the decisions
     * @param file the file the record is written to at tear-down
     */
    public DecisionRecordingStrategy(SchedulingStrategy delegate, Path file) {
        this.delegate = delegate;
        this.file = file;
    }

    private void append(String line) {
        synchronized (lines) {
            lines.add(line);
        }
    }

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltCheckerException {
        append("I " + iteration);
        delegate.initIteration(iteration, report);
    }

    @Override
    public boolean joinReturnsBeforeStart() {
        return delegate.joinReturnsBeforeStart();
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event)
            throws HaltTaskException, HaltExecutionException {
        append("E " + event.getType() + " " + event.getTaskId());
        try {
            delegate.updateEvent(event);
        } catch (RuntimeException | Error e) {
            append("EX " + e.getClass().getName());
            throw e;
        }
    }

    @Override
    public boolean runsTasksAfterMain() {
        return delegate.runsTasksAfterMain();
    }

    @Override
    public boolean needsAnEventInEachStep() {
        return delegate.needsAnEventInEachStep();
    }

    @Override
    public SchedulingChoice<?> nextTask() {
        SchedulingChoice<?> c;
        try {
            c = delegate.nextTask();
        } catch (RuntimeException | Error e) {
            append("NX " + e.getClass().getName());
            throw e;
        }
        append(describe(c));
        return c;
    }

    @Override
    public void resetIteration(int iteration) {
        append("R " + iteration);
        delegate.resetIteration(iteration);
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        try {
            delegate.teardown(report);
        } finally {
            write();
        }
    }

    /**
     * Returns the record line of a {@code nextTask} result.
     *
     * @param c the result, may be {@code null}
     * @return the line
     */
    static String describe(SchedulingChoice<?> c) {
        if (c == null) {
            return "N null";
        }
        if (c.isBlockExecution()) {
            return "N block-execution";
        }
        if (c.isBlockTask()) {
            return "N block-task " + c.getTaskId();
        }
        if (c.isEnd()) {
            return "N end";
        }
        return "N task " + c.getTaskId() + " " + value(c.getValue());
    }

    /**
     * Returns the deterministic printed form of a delivered value.
     *
     * @param v the value, may be {@code null}
     * @return the printed form
     */
    static String value(SchedulingChoiceValue v) {
        if (v == null) {
            return "-";
        }
        if (v instanceof PrimitiveValue p) {
            return "prim:" + primitive(p);
        }
        if (v instanceof ObjectValue o) {
            Object x = o.asObject();
            return "obj:" + o.type() + ":" + (x == null ? "null" : x.getClass().getName());
        }
        if (v instanceof MpDeliveryValue || v instanceof MpFaultValue) {
            return "mp:" + v;
        }
        return "other:" + v.getClass().getName();
    }

    /**
     * Returns a primitive value as number, boolean or string, whichever it holds.
     *
     * @param p the value
     * @return the printed form
     */
    private static String primitive(PrimitiveValue p) {
        try {
            return "num:" + p.asInteger();
        } catch (RuntimeException notNumber) {
            try {
                return "bool:" + p.asBoolean();
            } catch (RuntimeException notBoolean) {
                try {
                    return "str:" + p.asString();
                } catch (RuntimeException notString) {
                    return "?";
                }
            }
        }
    }

    /** Writes the record to a temporary file and renames it into place. */
    private void write() {
        List<String> copy;
        synchronized (lines) {
            copy = new ArrayList<>(lines);
        }
        try {
            Path dir = file.toAbsolutePath().getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, copy, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.err.println("decision record not written: " + file + ": " + e);
        }
    }
}
