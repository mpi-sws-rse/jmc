package org.mpi_sws.jmc.strategies;

import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.scheduling.Scheduler;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

/**
 * The scheduling strategy is responsible for deciding which thread to schedule next.
 *
 * <p>It is used by the {@link Scheduler} to decide which thread to schedule next. The {@link
 * Scheduler} is in turn used by the {@link JmcRuntime} to manage the execution of threads.
 *
 * <p>Because JMC serializes execution, a strategy is never entered concurrently: {@link
 * SchedulingStrategy#updateEvent} runs on the single currently-running task, while {@link
 * SchedulingStrategy#nextTask} runs, under the scheduler's lock, on the program thread that calls a
 * scheduler site, while every other program task is paused. The two therefore alternate rather than
 * overlap.
 */
public interface SchedulingStrategy {
    /**
     * Initializes the strategy for a new iteration.
     *
     * @param iteration the number of the iteration
     * @param report the model checker report for the run
     * @throws HaltCheckerException if the strategy decides the whole check must stop
     */
    void initIteration(int iteration, JmcModelCheckerReport report) throws HaltCheckerException;

    /**
     * Updates the strategy with an event that has occurred.
     *
     * <p>May be left empty if the strategy does not consume events.
     *
     * @param event the event that occurred
     * @throws HaltTaskException if the originating task must be halted
     * @throws HaltExecutionException if the current execution must be halted
     */
    void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException;

    /**
     * Tells of a write, or of an update of an atomic object, which may have left the value as it was,
     * by a task that is being stopped because the execution has ended, for example in a {@code finally}
     * block. It is no event of the execution and is not given to {@link #updateEvent}, but the value
     * stays in memory: a strategy that takes the value of a static field, or of a field of an object
     * that is not created again, for its initial one in the next execution has to know of the write.
     * Must not throw.
     *
     * @param event the write, or the read event of the update
     */
    default void writtenAfterTheEnd(JmcRuntimeEvent event) {}

    /**
     * Tells that main has ended the check itself, by a {@link HaltCheckerException} that says "done" or
     * "out of time". The execution under way is not complete, and none follows it. Called once, before the
     * strategy is offered the failure of another task, and before {@link #resetIteration}. A strategy that says
     * whether it has explored every execution must say no.
     *
     * @return a failure of the program that the strategy has found in this execution and not reported yet,
     *     or {@code null}
     */
    default String endedByTheProgram() {
        return null;
    }

    /**
     * Whether executions are left that the strategy would still explore. Asked when the bound on iterations, or
     * the checker's watch of the heap, ends the check without a failure, at most once, after the last {@link
     * #resetIteration} and after {@link ExecutionReportingStrategy#reportLastIteration}. If so, the check ends as
     * incomplete, and the report says why. A strategy that never claims to have explored every execution leaves
     * the default, and must leave it: the checker takes a strategy that defines this method for one that explores
     * every execution.
     *
     * <p>No iteration follows, so the strategy may search for the next execution to find the answer, and change
     * its state by that; {@link #teardown} must still work. It must say no if the bound is exactly the number of
     * iterations that the exploration needs.
     *
     * @return whether the exploration is not complete
     */
    default boolean hasUnexplored() {
        return false;
    }

    /**
     * Whether the strategy itself ends its exploration when the heap of the JVM is nearly full, and says so in the
     * report. The checker then leaves the heap to the strategy; for any other strategy it looks at the heap
     * between two iterations and ends the check there.
     *
     * @return whether the strategy watches the heap
     */
    default boolean watchesTheHeap() {
        return false;
    }

    /**
     * Returns the next scheduling choice to apply.
     *
     * <p>May return {@code null} if no task is runnable yet; the scheduling step retries in that
     * case.
     *
     * @return the next {@link SchedulingChoice}, or {@code null} if none is available
     */
    SchedulingChoice<?> nextTask();

    /**
     * Whether a join of a thread that is not started returns at once, as in Java. If another task
     * can start the thread, the result of the join depends on the order of the two, and nothing but
     * the schedule tells the strategy about it: a strategy that does not choose among all runnable
     * tasks at each step would miss executions. Without it, the join waits for the end of the thread.
     *
     * @return {@code false} unless the strategy overrides it
     */
    default boolean joinReturnsBeforeStart() {
        return false;
    }

    /**
     * Resets the strategy's per-iteration state.
     *
     * @param iteration the number of the iteration being reset
     */
    void resetIteration(int iteration);

    /**
     * Tears down the strategy, allowing it to release any resources.
     *
     * @param report the model checker report for the run
     */
    void teardown(JmcModelCheckerReport report);

    /**
     * Asked when the strategy has no next task although main has not ended and every task that has
     * not ended waits: the program is in a deadlock. The strategy looks again whether that is so.
     *
     * @return {@code true} to end this execution: all tasks are stopped, main last, and the
     *     check goes on with the next execution; {@code false}, the default, to leave the tasks as they are
     */
    default boolean endsExecutionAtDeadlock() {
        return false;
    }

    /**
     * Whether the strategy runs an execution again step by step, with one step for each of the events
     * that it orders. A step without such an event would then stand for the next one, and the wrong
     * task would run.
     *
     * @return {@code true} if an operation without such an event must not take a step ({@link
     *     org.mpi_sws.jmc.runtime.JmcRuntime#yieldWithoutEvent}); {@code false} by default
     */
    default boolean needsAnEventInEachStep() {
        return false;
    }

    /**
     * Whether the strategy stopped the current execution because of a deadlock. What the program
     * does after that, for example in a {@code finally} block, is not part of the execution, and
     * the strategy gets no event of it.
     *
     * @return whether the current execution has ended in a deadlock
     */
    default boolean endedInDeadlock() {
        return false;
    }

    /**
     * Whether the current execution ended in a deadlock and counts for the number of iterations. An
     * estimator that goes on from the deadlock with another execution does not count it.
     *
     * @return whether the current execution is a deadlock that counts
     */
    default boolean countsDeadlock() {
        return endedInDeadlock();
    }

    /**
     * Whether the strategy has to be told why a task of a thread pool runs after another one. The
     * pools then report the start of a task at its submission and, with one worker, order the task
     * after the one before it. A task that has to wait for one of several workers ends the check as
     * not supported.
     *
     * <p>Needed by a strategy that reorders the events of an execution: without it, it takes the tasks
     * of a pool as concurrent, also if there are more of them than workers.
     *
     * @return {@code true} if the pools report the order; {@code false} by default
     */
    default boolean needsOrderOfPoolTasks() {
        return false;
    }

    /**
     * Whether the strategy needs the accesses to array elements as events. A strategy that claims to
     * explore every execution needs them: it takes an access that it does not see as one that no other
     * task can influence. They cost events and time, so the other strategies do without them.
     *
     * @return {@code true} if they are reported; {@code false} by default
     */
    default boolean needsArrayElements() {
        return false;
    }

    /**
     * Whether the strategy runs the beginning of an earlier execution again and needs the program to do the
     * same there. It cannot use a program whose random numbers differ in each execution.
     *
     * @return {@code true} if it does; {@code false} by default
     */
    default boolean repeatsExecutions() {
        return false;
    }

    /**
     * Whether a check has to say that the strategy can miss a race on an array element, if tasks of the program
     * share one: the strategy switches tasks at the accesses to a field, but not at those to an element.
     *
     * @return {@code false} by default
     */
    default boolean missesRacesOnArrayElements() {
        return false;
    }

    /**
     * Tells of an object that a task has created, before any other task can have it, unless its constructor gives it away.
     * For the program's own code only with the agent option {@code readValues}; JMC's own classes always tell. The same
     * object can come several times; the first call counts, since a {@code toArray()} of the program can return an array
     * that another task has made. This is no event: the method neither yields nor throws, and
     * must not keep the object longer than the execution.
     *
     * <p>Events can name an object that never comes here: one made before this execution; an enum constant or a {@code Class};
     * one made by reflection, by deserialization, by code that is not instrumented, or by the clean-up of a stopped task;
     * one made while the JVM runs a static initializer, also by the code that this calls. Most classes run theirs again
     * in every later execution, and the objects do come then: see the event {@code START_STATIC_INIT_EVENT};
     * and an inner array of {@code Array.newInstance}. An object comes too late if the constructor of a superclass that is
     * not instrumented calls a method that the object's class overrides. With {@code
     * instrumentationLevel=sync_points_only} no object that the program's own code makes comes here, but the events of
     * its locks remain and name them.
     *
     * @param taskId the task
     * @param object the object or array
     */
    default void created(Long taskId, Object object) {}

    /**
     * Called by the task that makes a new task, such as a thread that is not started yet. This is no event.
     *
     * @param taskId the new task
     */
    default void newTask(Long taskId) {}

    /**
     * Whether {@link #created} is called. A strategy that defines that method has to return {@code true} here: the call
     * costs time, since the stack of the calling thread is looked at for each object.
     *
     * @return {@code false} by default
     */
    default boolean needsCreatedObjects() {
        return false;
    }

    /**
     * Whether the strategy explores executions of the Java memory model, but none in which a read gives the default
     * value of a final field although the field has been written. Java allows that if the constructor hands out its
     * object after the write and before it ends (JLS 17.5). A check is then incomplete if a
     * constructor runs that can do so.
     *
     * @return {@code false} by default: with sequential consistency there is no such execution
     */
    default boolean missesDefaultsOfFinalFields() {
        return false;
    }

    /**
     * What every result of this strategy takes for granted and the strategy does not check, whatever the program does.
     * The checker states it with each result. What only some programs make necessary is noted during the check instead,
     * see {@link org.mpi_sws.jmc.runtime.CheckAssumptions}.
     *
     * @return a sentence without a full stop, or {@code null}, the default, if there is nothing to state
     */
    default String premise() {
        return null;
    }

    /**
     * How a class may be initialized at its first use in each execution under this strategy. A subclass inherits the
     * answer, so it has to answer itself if it cannot handle the same.
     *
     * @return {@link StaticInitRules#NONE} by default: it is refused
     */
    default StaticInitRules staticInitRules() {
        return StaticInitRules.NONE;
    }

    /**
     * Whether the strategy knows an atomic update as one event: a read event with the parameters {@code
     * updateWrites} and {@code updateValue}. A strategy that orders the accesses to a location and does
     * not know them would take the update as a read and miss the orders of two updates. It gets a read
     * and a write under a lock instead.
     *
     * @return {@code false} by default
     */
    default boolean knowsUpdateEvents() {
        return false;
    }

    /**
     * Whether the other tasks run on after main has ended, as the JVM does. The iteration then ends
     * when the strategy chooses main (task 1) once more, which it does when no other task can run.
     * Otherwise the iteration ends with main, and what is left of the other tasks is dropped.
     *
     * <p>A strategy that claims to explore every execution needs this: an event that it never sees
     * takes part in no execution that it explores. The iteration then does not end while a task that
     * main has not joined can still run; a task that never ends, a daemon thread too, keeps it for ever.
     *
     * @return {@code true} if the other tasks run on; {@code false} by default
     */
    default boolean runsTasksAfterMain() {
        return false;
    }
}
