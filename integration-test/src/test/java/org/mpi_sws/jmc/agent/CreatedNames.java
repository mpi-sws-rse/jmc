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
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Notes each object that the strategy is told of once, under the class it has. Not in a package that is instrumented. */
public final class CreatedNames extends RandomSchedulingStrategy {
    public final List<String> names = new ArrayList<>();
    /** The names from before the program. */
    public final List<String> before = new ArrayList<>();
    public final List<Long> threads = new ArrayList<>();
    public final List<Object> monitors = new ArrayList<>();
    /** The classes of the objects that an event names before the strategy was told of them. */
    public final Set<String> unknown = new TreeSet<>();
    /** The same for objects that are written. */
    public final Set<String> unknownValues = new TreeSet<>();
    private final Map<Object, Long> creators = new IdentityHashMap<>();
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    public CreatedNames(String path) {
        super(1L, path);
    }

    @Override
    public boolean needsCreatedObjects() {
        return true;
    }

    /**
     * The program begins. What came before is of the static initializers of all classes that the JVM has loaded, those
     * of other tests included, which JMC runs again at the start of an execution.
     */
    public void begin() {
        before.addAll(names);
        names.clear();
        threads.clear();
        monitors.clear();
        unknown.clear();
        unknownValues.clear();
    }

    @Override
    public void created(Long taskId, Object object) {
        if (!taskId.equals(creators.computeIfAbsent(object, o -> taskId))) {
            unknown.add("two creators of " + object.getClass().getSimpleName());
        }
        if (seen.add(object)) {
            names.add(taskId + " " + object.getClass().getSimpleName());
            if (object instanceof JmcThread thread) {
                threads.add(thread.getTaskId());
            }
        }
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltExecutionException {
        if (event.getParams() != null) {
            for (String key : List.of("instance", "object")) {
                Object instance = JmcRuntimeUtils.objectOfMonitor(event.getParam(key));
                if (instance != null && !seen.contains(instance)) {
                    unknown.add(event.getType() + " " + instance.getClass().getSimpleName());
                }
            }
            Object value = event.getParam("newValue");
            if (value != null && !seen.contains(value) && !(value instanceof Number || value instanceof Boolean)) {
                unknownValues.add(value.getClass().getName());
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
