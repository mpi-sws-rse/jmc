package scala.concurrent.impl;

import java.util.concurrent.locks.AbstractQueuedSynchronizer;

public final class CompletionLatch extends AbstractQueuedSynchronizer {
    @Override
    protected int tryAcquireShared(int ignored) {
        return getState() != 0 ? 1 : -1;
    }

    @Override
    protected boolean tryReleaseShared(int ignored) {
        setState(1);
        return true;
    }
}
