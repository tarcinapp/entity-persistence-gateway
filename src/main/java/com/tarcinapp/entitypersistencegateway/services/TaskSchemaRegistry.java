package com.tarcinapp.entitypersistencegateway.services;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties.AliasConfig;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties.ControllerConfig;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties.TaskConfig;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties.TaskFamilyConfig;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

/**
 * Pre-compiles all task {@code requestSchema} JSON strings into
 * {@link JsonSchema} objects at application startup.
 *
 * <p>Key format: {@code {controllerName}:{family}:{taskName}}</p>
 *
 * <p>Critical difference from {@code ValidateRequestBodyByKindSchema}: task
 * schemas are NEVER merged with the EPS base schema because task payloads are
 * not EPS record shapes. The operator-supplied {@code requestSchema} string is
 * compiled directly.</p>
 */
@Component
@Slf4j
public class TaskSchemaRegistry {

    private static final JsonSchemaFactory SCHEMA_FACTORY =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7);

    @Autowired
    private OpenApiProperties openApiProperties;

    /**
     * Map from {@code "controllerName:family:taskName"} to the compiled schema.
     * A null value here means the task is known but validation is disabled.
     * A missing entry means the task is completely unknown (→ 404 from TaskResolution).
     */
    private final Map<String, JsonSchema> schemaMap = new HashMap<>();

    /**
     * Set of all registered task keys (regardless of whether a schema was compiled).
     * Used by TaskResolution to validate task existence independently of schema presence.
     */
    private final java.util.Set<String> registeredTaskKeys = new java.util.HashSet<>();

    @PostConstruct
    public void compileSchemas() {
        schemaMap.clear();
        registeredTaskKeys.clear();

        Map<String, ControllerConfig> controllers = openApiProperties.getControllers();
        if (controllers == null) return;

        for (Map.Entry<String, ControllerConfig> entry : controllers.entrySet()) {
            String controllerName = entry.getKey();
            ControllerConfig ctrl = entry.getValue();

            // Base-generic tasks
            if (ctrl.getTasks() != null) {
                registerTaskFamily(controllerName, ctrl.getTasks());
            }

            // Kind-alias tasks
            if (ctrl.getAliases() != null) {
                for (AliasConfig alias : ctrl.getAliases()) {
                    if (alias.getAlias() != null && alias.getTasks() != null) {
                        registerTaskFamily(alias.getAlias(), alias.getTasks());
                    }
                }
            }
        }

        log.info("TaskSchemaRegistry initialized: {} task entries registered ({} with compiled schemas)",
                registeredTaskKeys.size(), schemaMap.size());
    }

    private void registerTaskFamily(String controllerName, TaskFamilyConfig familyConfig) {
        registerTaskList(controllerName, "exec", familyConfig.getExec());
        registerTaskList(controllerName, "calc", familyConfig.getCalc());
    }

    private void registerTaskList(String controllerName, String family, List<TaskConfig> tasks) {
        if (tasks == null) return;
        for (TaskConfig task : tasks) {
            if (task.getName() == null) {
                log.warn("Task entry with null name under controller '{}' family '{}' — skipped", controllerName, family);
                continue;
            }
            String key = buildKey(controllerName, family, task.getName());
            registeredTaskKeys.add(key);

            // validationEnabled=false → skip compilation
            if (Boolean.FALSE.equals(task.getValidationEnabled())) {
                log.debug("Task '{}' has validationEnabled=false — schema compilation skipped", key);
                continue;
            }

            // No requestSchema → no compiled schema (validation inactive; pass-through)
            if (task.getRequestSchema() == null) {
                log.debug("Task '{}' has no requestSchema — runtime validation inactive", key);
                continue;
            }

            try {
                JsonSchema compiled = SCHEMA_FACTORY.getSchema(task.getRequestSchema());
                schemaMap.put(key, compiled);
                log.debug("Compiled requestSchema for task '{}'", key);
            } catch (Exception e) {
                log.error("Failed to compile requestSchema for task '{}': {}", key, e.getMessage(), e);
            }
        }
    }

    /**
     * Returns the compiled {@link JsonSchema} for the given task, or {@code null}
     * if no schema was compiled (task has no requestSchema or validationEnabled=false).
     *
     * @throws IllegalArgumentException if the task key is not registered (task is unknown)
     */
    public JsonSchema getCompiledSchema(String controllerName, String family, String taskName) {
        String key = buildKey(controllerName, family, taskName);
        if (!registeredTaskKeys.contains(key)) {
            return null; // unknown task — TaskResolution handles the 404
        }
        return schemaMap.get(key); // may be null (validation inactive)
    }

    /**
     * Returns {@code true} if the task is declared in config (regardless of schema presence).
     * Used by {@code TaskResolutionGatewayFilterFactory} to enforce the allow-list.
     */
    public boolean isTaskRegistered(String controllerName, String family, String taskName) {
        return registeredTaskKeys.contains(buildKey(controllerName, family, taskName));
    }

    private static String buildKey(String controllerName, String family, String taskName) {
        return controllerName + ":" + family + ":" + taskName;
    }
}
