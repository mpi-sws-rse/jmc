package org.mpi_sws.jmc.agent.visitors;

/**
 * Mutable result of the Phase-1 synchronization pre-scan.
 *
 * <p>{@link JmcVisitor#transform} creates one instance and passes it to {@link JmcSyncScanVisitor},
 * which sets the flag below while scanning the class. The instance is then handed to {@link
 * JmcSyncMethodVisitor}, which must know it before it starts rewriting method bodies.
 */
public class JmcSyncScanData {
    /** True if any method contains a synchronized block ({@code MONITORENTER}/{@code MONITOREXIT}). */
    private boolean hasSyncBlocks;

    /**
     * Returns true if the class has synchronized blocks.
     *
     * @return true if the class has synchronized blocks, false otherwise
     */
    public boolean hasSyncBlocks() {
        return hasSyncBlocks;
    }

    /**
     * Sets whether the class has synchronized blocks.
     *
     * @param hasSyncBlocks true if the class has synchronized blocks, false otherwise
     */
    public void setHasSyncBlocks(boolean hasSyncBlocks) {
        this.hasSyncBlocks = hasSyncBlocks;
    }
}
