package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Notes each object that the strategy is told of once, under the class it has. Not in a package that is instrumented. */
public final class CreatedNames extends RandomSchedulingStrategy {
    public final List<String> names = new ArrayList<>();
    public final List<Long> threads = new ArrayList<>();
    public final List<Object> monitors = new ArrayList<>();
    /** The classes of the objects that a task has written before the strategy was told of them. */
    public final Set<String> unknown = new TreeSet<>();
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    public CreatedNames(String path) {
        super(1L, path);
    }

    @Override
    public void created(Long taskId, Object object) {
        if (seen.add(object)) {
            names.add(taskId + " " + object.getClass().getSimpleName());
            if (object instanceof JmcThread thread) {
                threads.add(thread.getTaskId());
            }
        }
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltExecutionException {
        if (event.getType() == JmcRuntimeEvent.Type.WRITE_EVENT) {
            Object instance = event.getParam("instance");
            if (instance != null && !seen.contains(instance)) {
                unknown.add(instance.getClass().getSimpleName());
            }
        }
        if (event.getType() == JmcRuntimeEvent.Type.START_EVENT
                && event.getTaskId() != 1L
                && !threads.contains(event.getTaskId())) {
            unknown.add("task " + event.getTaskId());
        }
        if (event.getType() == JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT) {
            monitors.add(JmcRuntimeUtils.objectOfMonitor(event.getParam("instance")));
        }
        super.updateEvent(event);
    }
}
