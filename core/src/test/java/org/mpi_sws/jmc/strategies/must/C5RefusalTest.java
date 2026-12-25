package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mpi_sws.jmc.strategies.must.MustStrategy.GraphSink;
import org.mpi_sws.jmc.strategies.must.MustStrategy.SplitControl;
import org.mpi_sws.jmc.strategies.must.MustStrategy.WitnessSink;

import java.lang.reflect.Proxy;
import java.util.List;

/** Refusals (DESIGN-A.md section 6; N14), with the real engine behind {@code RunControl}. */
class C5RefusalTest {

    /** Named tasks, and samples of the refusals of commit 4. */
    @Test
    void programs() throws Exception {
        C5Jvm.expect(C5Cases.single("refuse/"));
        C5Jvm.expectOff(C5Cases.single("refuse/"));
        C5Jvm.expect("names/known-tasks", "names/known-tasks" + C5Cases.OFF);
    }

    /** A START of a task without a creation, while the gate is open: section 6, table, START; 4.8 (14), 1061-1069. */
    @Test
    void startOfAnUnregisteredTask() throws Exception {
        C5Jvm.expect(C5Cases.single("start/"));
        C5Jvm.expectOff(C5Cases.single("start/"));
    }

    /** Shared memory. */
    @Test
    void options() throws Exception {
        C5Jvm.expect(C5Cases.single("option/"));
        C5Jvm.expectOff(C5Cases.single("option/"));
    }

    private static <T> T dummy(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            throw new AssertionError("used");
        }));
    }

    private static void refused(String what, Executable call) {
        try {
            call.execute();
        } catch (IllegalStateException | UnsupportedOperationException e) {
            return;
        } catch (Throwable t) {
            fail(what + " threw " + t);
        }
        fail(what + " was accepted");
    }

    /** "Their setters also refuse on a strategy of this mode": assertions as err, split, online check, export. */
    @Test
    void setters() {
        MustStrategy s = (MustStrategy) C5Adapter.engine(new RunControl(CutoffRun.Options.defaults(), false));
        refused("setAssertionsAsErr", () -> s.setAssertionsAsErr(true));
        refused("setSplitControl", () -> s.setSplitControl(dummy(SplitControl.class)));
        refused("checkAgainst", () -> s.checkAgainst(null));
        refused("writeGraphs", () -> s.writeGraphs(dummy(GraphSink.class)));
        refused("writeWitnesses", () -> s.writeWitnesses(dummy(WitnessSink.class)));
        assertTrue(List.of(CutoffEngine.class.getInterfaces()).contains(
                org.mpi_sws.jmc.strategies.SchedulingStrategy.class));
    }
}
