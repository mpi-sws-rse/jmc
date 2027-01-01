package org.mpi_sws.jmctests.libraries;

import java.util.Set;
import org.apache.commons.pool2.impl.PoolHarness;
import org.junit.jupiter.api.Test;

/**
 * Commons Pool 2.13.1: {@code GenericObjectPool} and its deque. No error is known. The outcomes are derived by hand,
 * and so are the executions of the two programs on the deque. The other numbers of executions are those that JMC gave.
 */
public class PoolTest {
    @Test
    public void exhausted() throws Exception {
        Check.trust(PoolHarness.Exhausted.class, 12, 0, Set.of("made=1 active=0 idle=1"));
    }

    @Test
    public void noBlock() throws Exception {
        Check.trust(PoolHarness.NoBlock.class, 6, 0, Set.of("exhausted", "made=1 active=0 idle=1"));
    }

    @Test
    public void returnAndClose() throws Exception {
        Check.trust(PoolHarness.ReturnAndClose.class, 22, 0, Set.of("destroyed=1"));
    }

    @Test
    public void deque() throws Exception {
        Check.trust(PoolHarness.Deque.class, 6, 0, Set.of("in=1 out=0", "in=1 out=1", "in=2 out=1"));
    }

    @Test
    public void dequeWait() throws Exception {
        Check.trust(PoolHarness.DequeWait.class, 2, 0, Set.of("taken=1"));
    }
}
