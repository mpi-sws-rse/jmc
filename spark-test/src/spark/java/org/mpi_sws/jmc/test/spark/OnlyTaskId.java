package org.mpi_sws.jmc.test.spark;

import java.io.Closeable;
import org.apache.spark.TaskContext;
import org.apache.spark.TaskContext$;
import org.apache.spark.executor.TaskMetrics;
import org.apache.spark.memory.TaskMemoryManager;
import org.apache.spark.metrics.source.Source;
import org.apache.spark.resource.ResourceInformation;
import org.apache.spark.shuffle.FetchFailedException;
import org.apache.spark.util.AccumulatorV2;
import org.apache.spark.util.PostStatusUpdateListener;
import org.apache.spark.util.TaskCompletionListener;
import org.apache.spark.util.TaskFailureListener;
import org.apache.spark.util.TaskInterruptListener;
import scala.Function0;
import scala.Option;
import scala.math.BigDecimal;

/** A task context of ours that only knows the id of its task. Every other method throws. */
final class OnlyTaskId extends TaskContext {

    private static final long serialVersionUID = 1L;

    private final long task;

    private OnlyTaskId(long task) {
        this.task = task;
    }

    /** Makes the calling thread run as this task. */
    static void enter(long task) {
        TaskContext$.MODULE$.setTaskContext(new OnlyTaskId(task));
    }

    @Override
    public long taskAttemptId() {
        return task;
    }

    private static UnsupportedOperationException unused() {
        return new UnsupportedOperationException("not part of this context");
    }

    @Override
    public boolean isCompleted() {
        throw unused();
    }

    @Override
    public boolean isFailed() {
        throw unused();
    }

    @Override
    public boolean isInterrupted() {
        throw unused();
    }

    @Override
    public TaskContext addTaskCompletionListener(TaskCompletionListener listener) {
        throw unused();
    }

    @Override
    public TaskContext addTaskFailureListener(TaskFailureListener listener) {
        throw unused();
    }

    @Override
    public TaskContext addTaskPreCompletionListener(TaskCompletionListener listener) {
        throw unused();
    }

    @Override
    public TaskContext addTaskInterruptListener(TaskInterruptListener listener) {
        throw unused();
    }

    @Override
    public TaskContext addPostStatusUpdateListener(PostStatusUpdateListener listener) {
        throw unused();
    }

    @Override
    public void invokePostStatusUpdateListeners() {
        throw unused();
    }

    @Override
    public int stageId() {
        throw unused();
    }

    @Override
    public int stageAttemptNumber() {
        throw unused();
    }

    @Override
    public int partitionId() {
        throw unused();
    }

    @Override
    public int numPartitions() {
        throw unused();
    }

    @Override
    public int attemptNumber() {
        throw unused();
    }

    @Override
    public String getLocalProperty(String key) {
        throw unused();
    }

    @Override
    public BigDecimal cpuAmount() {
        throw unused();
    }

    @Override
    public scala.collection.immutable.Map<String, ResourceInformation> resources() {
        throw unused();
    }

    @Override
    public java.util.Map<String, ResourceInformation> resourcesJMap() {
        throw unused();
    }

    @Override
    public TaskMetrics taskMetrics() {
        throw unused();
    }

    @Override
    public scala.collection.immutable.Seq<Source> getMetricsSources(String sourceName) {
        throw unused();
    }

    @Override
    public void killTaskIfInterrupted() {
        throw unused();
    }

    @Override
    public Option<String> getKillReason() {
        throw unused();
    }

    @Override
    public TaskMemoryManager taskMemoryManager() {
        throw unused();
    }

    @Override
    public void registerAccumulator(AccumulatorV2<?, ?> accumulator) {
        throw unused();
    }

    @Override
    public void setFetchFailed(FetchFailedException failure) {
        throw unused();
    }

    @Override
    public void markInterrupted(String reason) {
        throw unused();
    }

    @Override
    public void markTaskFailed(Throwable error) {
        throw unused();
    }

    @Override
    public void markTaskCompleted(Option<Throwable> error) {
        throw unused();
    }

    @Override
    public Option<FetchFailedException> fetchFailed() {
        throw unused();
    }

    @Override
    public java.util.Properties getLocalProperties() {
        throw unused();
    }

    @Override
    public boolean interruptible() {
        throw unused();
    }

    @Override
    public void pendingInterrupt(Option<Thread> threadToInterrupt, String reason) {
        throw unused();
    }

    @Override
    public <T extends Closeable> T createResourceUninterruptibly(Function0<T> resourceBuilder) {
        throw unused();
    }
}
