package org.mpi_sws.jmc.test.locks;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Static synchronized methods of a class whose static initializer runs at the first call. Apart from {@link
 * MonitorRulesTest}, because JMC repeats that initializer in all later checks of the JVM.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StaticMethodOfInitializedClassTest {

    static class WithInitializer {
        static final Object SOME = new Object();

        static synchronized void visit(MonitorRulesTest.Room room) {
            room.visit();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void excludeEachOther(String strategy) throws Exception {
        MonitorRulesTest.run(
                strategy,
                () -> {
                    MonitorRulesTest.Room room = new MonitorRulesTest.Room();
                    MonitorRulesTest.both(
                            () -> WithInitializer.visit(room), () -> WithInitializer.visit(room));
                });
    }
}
