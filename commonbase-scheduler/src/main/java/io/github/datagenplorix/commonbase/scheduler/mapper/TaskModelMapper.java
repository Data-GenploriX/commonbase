package io.github.datagenplorix.commonbase.scheduler.mapper;

import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.datagenplorix.commonbase.scheduler.api.TaskDefinition;
import io.github.datagenplorix.commonbase.scheduler.api.TaskRun;
import io.github.datagenplorix.commonbase.scheduler.execution.TaskRunSnapshot;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskDefinitionEntity;
import io.github.datagenplorix.commonbase.scheduler.persistence.TaskRunEntity;

/**
 * Converts between persistence entities and the public scheduler API models.
 */
@Component
public class TaskModelMapper {

    private static final Logger log = LoggerFactory.getLogger(TaskModelMapper.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final ObjectMapper objectMapper;

    public TaskModelMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public TaskDefinition toDefinition(TaskDefinitionEntity entity) {
        return new TaskDefinition(
                entity.getCode(),
                entity.getName(),
                entity.getHandlerType(),
                entity.getCronExpression(),
                entity.getTimezone(),
                parseParams(entity.getParams()),
                entity.isEnabled(),
                entity.isPaused(),
                entity.getTimeoutSeconds(),
                entity.getRetryMaxAttempts(),
                entity.getRetryBackoffSeconds(),
                entity.getConcurrencyPolicy(),
                entity.getMisfirePolicy());
    }

    public TaskRun toRun(TaskRunEntity entity) {
        return new TaskRun(
                entity.getId(),
                entity.getRunId(),
                entity.getTaskCode(),
                entity.getTriggerType(),
                entity.getStatus(),
                entity.getAttempt(),
                entity.getIdempotencyKey(),
                entity.getScheduledFireTime(),
                entity.getStartedAt(),
                entity.getFinishedAt(),
                entity.getErrorMessage(),
                entity.getCreatedAt());
    }

    public Map<String, Object> parseParams(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? new LinkedHashMap<>() : new LinkedHashMap<>(parsed);
        } catch (JacksonException exception) {
            log.warn("stored task params are not a valid JSON object; using empty params");
            return new LinkedHashMap<>();
        }
    }

    public String writeParams(Map<String, Object> params) {
        try {
            return objectMapper.writeValueAsString(params == null ? Map.of() : params);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("params must be a JSON object", exception);
        }
    }

    /**
     * Captures the execution-relevant fields of the task definition at the
     * moment a run is created. Later edits to the task must not change the
     * handler, params, timeout or retry policy of this run.
     */
    public String writeRunSnapshot(TaskDefinitionEntity entity) {
        TaskRunSnapshot snapshot = new TaskRunSnapshot(
                TaskRunSnapshot.CURRENT_VERSION,
                entity.getHandlerType(),
                parseParams(entity.getParams()),
                entity.getTimeoutSeconds(),
                entity.getRetryMaxAttempts(),
                entity.getRetryBackoffSeconds());
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (JacksonException exception) {
            throw new IllegalStateException("failed to serialize task run definition snapshot", exception);
        }
    }

    /**
     * Reads a stored run snapshot.
     *
     * @return {@code null} when the run predates snapshots (NULL/blank column)
     * @throws IllegalArgumentException when a non-empty snapshot is malformed,
     *                                  unsupported or incomplete; callers must
     *                                  fail the run closed instead of falling
     *                                  back to a possibly changed definition
     */
    public TaskRunSnapshot readRunSnapshot(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            TaskRunSnapshot snapshot = objectMapper.readValue(json, TaskRunSnapshot.class);
            if (snapshot == null) {
                throw new IllegalArgumentException("empty task run definition snapshot");
            }
            return snapshot;
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("invalid task run definition snapshot", exception);
        }
    }
}
