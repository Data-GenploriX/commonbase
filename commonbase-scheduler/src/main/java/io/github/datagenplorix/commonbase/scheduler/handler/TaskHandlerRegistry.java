package io.github.datagenplorix.commonbase.scheduler.handler;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskHandler;

/**
 * Registry of all {@link TaskHandler} Spring beans, keyed by
 * {@link TaskHandler#type()}. Duplicate types fail application startup.
 */
@Component
public class TaskHandlerRegistry {

    private final Map<String, TaskHandler> handlers;

    public TaskHandlerRegistry(List<TaskHandler> handlers) {
        Map<String, TaskHandler> sorted = new TreeMap<>();
        for (TaskHandler handler : handlers) {
            String type = handler.type();
            if (type == null || type.isBlank()) {
                throw new IllegalStateException(
                        "TaskHandler " + handler.getClass().getName() + " must declare a non-blank type()");
            }
            TaskHandler previous = sorted.putIfAbsent(type, handler);
            if (previous != null) {
                throw new IllegalStateException("Duplicate TaskHandler type '" + type + "': "
                        + previous.getClass().getName() + " and " + handler.getClass().getName());
            }
        }
        this.handlers = Collections.unmodifiableMap(sorted);
    }

    public Optional<TaskHandler> find(String type) {
        return Optional.ofNullable(handlers.get(type));
    }

    public List<TaskHandler> all() {
        return List.copyOf(handlers.values());
    }
}
