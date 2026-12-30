package org.mpi_sws.jmc.runtime.scheduling;

import java.util.Arrays;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.ThreadExit;

/**
 * Counts the events of one execution and tells when there are more than a bound. A thread that never
 * ends makes an execution that never ends, and the timeout of a check is looked at only between
 * executions.
 *
 * <p>An execution can also be ended for another reason, with {@link #stop}; it is reported the same way.
 *
 * <p>Synchronized, because the thread that ends an iteration need not be the one that counted.
 */
final class EventBound {

    /** The largest number of events of an execution; 0 for no bound. */
    private final long max;

    /** The number of events of the current execution. */
    private long events;

    /** The number of steps of the task that is being stopped, in its clean-up code. */
    private long afterTheStop;

    /** The task that is being stopped, or 0. */
    private long stopped;

    /** The number of events of each task, by task id. */
    private long[] eventsOfTask = new long[16];

    /** The thread that runs each task, by task id. */
    private Thread[] threadOfTask = new Thread[16];

    /** What to report, once the bound is passed or the current execution was stopped. */
    private String message;

    /** Whether the current execution was ended for its number of events. */
    private boolean ended;

    /**
     * Ends main if it goes on after its execution was ended. An {@link Error}, so that a program
     * that catches exceptions in a loop ends too.
     */
    static final class Exit extends Error implements ThreadExit {

        private static final long serialVersionUID = 1L;

        private Exit(String message) {
            super(message);
        }
    }

    EventBound(long max) {
        this.max = max;
    }

    /** Starts a new execution. */
    synchronized void reset() {
        events = 0;
        afterTheStop = 0;
        stopped = 0;
        message = null;
        ended = false;
        Arrays.fill(eventsOfTask, 0);
        Arrays.fill(threadOfTask, null);
    }

    /**
     * Counts an event, on the thread that reports it. The end of a task never passes the bound: it
     * may carry a failure of the program, and it ends the thread anyway.
     *
     * @param event the event
     * @throws Exit if the execution was ended already and this is an event of main, which has caught
     *     its halt. Another task gets there only if main starts it then; its first scheduling step
     *     halts main again.
     */
    synchronized void count(JmcRuntimeEvent event) {
        // An event of no task is counted under 0, which is no task's id.
        count(event.getTaskId() == null ? 0 : Math.toIntExact(event.getTaskId()), event.getType());
    }

    /**
     * Counts a step of a task that is no event, as if it was one. A loop of such steps has no end
     * otherwise.
     *
     * @param task the id of the task
     * @return whether the bound is passed; the task then has to yield, which ends the execution
     * @throws Exit as {@link #count(JmcRuntimeEvent)}
     */
    synchronized boolean countStep(long task) {
        count(Math.toIntExact(task), null);
        return passed();
    }

    /** A task is stopped. It has a count of its own, which goes on if the same task is stopped again. */
    synchronized void nextStop(long task) {
        if (task != stopped) {
            stopped = task;
            afterTheStop = 0;
        }
    }

    /**
     * Counts a step of the clean-up code of a task that is being stopped. The next task is stopped only when this
     * one has ended, and it can catch its stop in a loop.
     *
     * @param type the type of the event, or {@code null}
     * @throws Exit if there are more steps than the bound: the thread ends, and the execution goes on to its end
     */
    synchronized void countAfterTheStop(JmcRuntimeEvent.Type type) {
        if (max > 0 && ++afterTheStop > max && !isEnd(type)) {
            throw new Exit("the clean-up code of a stopped task has more than " + max + " steps");
        }
    }

    private void count(int task, JmcRuntimeEvent.Type type) {
        if (max <= 0) {
            exitMain(task, type);
            return;
        }
        if (task >= eventsOfTask.length) {
            int length = Math.max(task + 1, 2 * eventsOfTask.length);
            eventsOfTask = Arrays.copyOf(eventsOfTask, length);
            threadOfTask = Arrays.copyOf(threadOfTask, length);
        }
        eventsOfTask[task]++;
        // The thread that submits a task to a pool may report its start and its wait for the task before
        // it; the third event is reported by the worker.
        if (eventsOfTask[task] <= 3) {
            threadOfTask[task] = Thread.currentThread();
        }
        if (++events > max && !isEnd(type) && message == null) {
            message = describe();
        }
        exitMain(task, type);
    }

    private static boolean isEnd(JmcRuntimeEvent.Type type) {
        return type == JmcRuntimeEvent.Type.FINISH_EVENT || type == JmcRuntimeEvent.Type.HALT_EVENT;
    }

    /** Ends main at its next event, except its end, if the execution was ended already. */
    private void exitMain(int task, JmcRuntimeEvent.Type type) {
        if (ended && !isEnd(type) && task == 1) {
            throw new Exit(message);
        }
    }

    /**
     * Ends the execution at the next scheduling step, whatever its number of events.
     *
     * @param reason what to report, unless the execution is ended already
     */
    synchronized void stop(String reason) {
        if (message == null) {
            message = reason;
        }
    }

    /** Whether the bound is passed, whether or not the execution was ended for it. */
    synchronized boolean passed() {
        return message != null;
    }

    /**
     * Ends the execution if the bound is passed.
     *
     * @return what to report, or {@code null} if the execution goes on
     */
    synchronized String end() {
        ended = message != null;
        return message;
    }

    /** What to report if the execution was ended for its number of events, or {@code null}. */
    synchronized String message() {
        return ended ? message : null;
    }

    /** Names the thread with the most events; a worker of a pool runs several tasks. */
    private String describe() {
        long most = -1;
        int mostTask = 0;
        for (int i = 0; i < eventsOfTask.length; i++) {
            long sum = eventsOfTask[i];
            int task = i;
            for (int k = 0; k < eventsOfTask.length; k++) {
                if (k != i && threadOfTask[i] != null && threadOfTask[k] == threadOfTask[i]) {
                    sum += eventsOfTask[k];
                    task = eventsOfTask[k] > eventsOfTask[task] ? k : task;
                }
            }
            if (sum > most) {
                most = sum;
                mostTask = task;
            }
        }
        Thread thread = threadOfTask[mostTask];
        return "The check is incomplete: an execution has more than "
                + max
                + " events, "
                + most
                + " of them of thread "
                + (thread == null ? "" : "\"" + thread.getName() + "\" ")
                + "(task "
                + mostTask
                + "). Does this thread end? The bound is the parameter maxEvents, its default the"
                + " system property jmc.maxEvents.";
    }
}
