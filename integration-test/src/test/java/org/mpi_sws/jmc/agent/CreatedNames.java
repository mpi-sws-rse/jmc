package org.mpi_sws.jmc.agent;

import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Notes each object that the strategy is told of once, under the class it has. Not in a package that is instrumented. */
public final class CreatedNames extends RandomSchedulingStrategy {
    public final List<String> names = new ArrayList<>();
    public final List<Object> monitors = new ArrayList<>();
    private final Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());

    public CreatedNames(String path) {
        super(1L, path);
    }

    @Override
    public void created(Long taskId, Object object) {
        if (seen.add(object)) {
            names.add(taskId + " " + object.getClass().getSimpleName());
        }
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event) throws HaltExecutionException {
        if (event.getType() == JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT) {
            monitors.add(JmcRuntimeUtils.objectOfMonitor(event.getParam("instance")));
        }
        super.updateEvent(event);
    }
}
