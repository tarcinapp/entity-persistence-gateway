package com.tarcinapp.entitypersistencegateway.filters.common.request;

import java.util.HashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import com.networknt.schema.JsonSchema;
import com.tarcinapp.entitypersistencegateway.TaskContextAttr;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties;
import com.tarcinapp.entitypersistencegateway.config.OpenApiProperties.TaskConfig;
import com.tarcinapp.entitypersistencegateway.config.MdcContextLifterConfiguration;
import com.tarcinapp.entitypersistencegateway.services.TaskSchemaRegistry;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Gateway filter that resolves the requested {@code {taskName}} against the
 * declared allow-list for the matched route context, returning {@code 404} for
 * unknown task names and populating {@link TaskContextAttr} in the exchange for
 * downstream filters.
 *
 * <p>This filter takes <strong>no YAML args</strong> — both the task family and
 * the controller name are resolved from the matched route at request time:</p>
 * <ul>
 *   <li>{@code taskFamily} — read from {@code route.getMetadata().get("taskFamily")}.</li>
 *   <li>{@code controllerName} — if {@code {kindAlias}} is present in URI template
 *       variables the alias name is used (kind-alias context); otherwise
 *       {@code route.getMetadata().get("controllerName")} is used (base-generic context).</li>
 * </ul>
 *
 * <p>Additionally, this filter injects the following MDC keys so all downstream
 * log statements automatically carry task context:
 * {@code taskFamily}, {@code taskName}, {@code recordId}, {@code recordType},
 * {@code kindAlias} (kind-alias routes only).</p>
 */
@Component
@Slf4j
public class TaskResolutionGatewayFilterFactory
        extends AbstractGatewayFilterFactory<TaskResolutionGatewayFilterFactory.Config> {

    @Autowired
    private OpenApiProperties openApiProperties;

    @Autowired
    private TaskSchemaRegistry taskSchemaRegistry;

    public TaskResolutionGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {

            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            if (route == null) {
                log.error("TaskResolution: no route attribute found — misconfigured route");
                return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Internal routing error: route metadata unavailable"));
            }

            Map<String, String> uriVariables = ServerWebExchangeUtils.getUriTemplateVariables(exchange);

            // --- Resolve taskFamily from route metadata ---
            Object taskFamilyMeta = route.getMetadata().get("taskFamily");
            if (taskFamilyMeta == null) {
                log.error("TaskResolution: route '{}' has no 'taskFamily' metadata — misconfigured route", route.getId());
                return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Internal routing error: taskFamily metadata missing on route " + route.getId()));
            }
            String taskFamily = taskFamilyMeta.toString();

            // --- Resolve taskName from URI template variables ---
            String taskName = uriVariables.get("taskName");
            if (taskName == null || taskName.isBlank()) {
                log.error("TaskResolution: {taskName} URI template variable absent on route '{}'", route.getId());
                return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Internal routing error: taskName URI variable missing"));
            }

            // --- Resolve controllerName ---
            // Kind-alias routes: use {kindAlias} URI variable (e.g. "books")
            // Base-generic routes: use controllerName from route metadata (e.g. "entities")
            String kindAlias = uriVariables.get("kindAlias");
            String controllerName;
            if (kindAlias != null && !kindAlias.isBlank()) {
                controllerName = kindAlias;
            } else {
                Object ctrlMeta = route.getMetadata().get("controllerName");
                if (ctrlMeta == null) {
                    log.error("TaskResolution: route '{}' has no 'controllerName' metadata", route.getId());
                    return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                            "Internal routing error: controllerName metadata missing on route " + route.getId()));
                }
                controllerName = ctrlMeta.toString();
            }

            // --- Allow-list check ---
            if (!taskSchemaRegistry.isTaskRegistered(controllerName, taskFamily, taskName)) {
                log.debug("TaskResolution: task '{}' not found in allow-list for controller='{}' family='{}' — 404",
                        taskName, controllerName, taskFamily);
                return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Task not found: " + taskName));
            }

            // --- Resolve compiled schema (may be null if validation inactive) ---
            JsonSchema compiledSchema = taskSchemaRegistry.getCompiledSchema(controllerName, taskFamily, taskName);

            // Determine effective validationEnabled
            TaskConfig taskConfig = openApiProperties.getTaskConfig(controllerName, taskFamily, taskName);
            Boolean validationEnabled = null;
            if (taskConfig != null) {
                if (Boolean.FALSE.equals(taskConfig.getValidationEnabled())) {
                    validationEnabled = Boolean.FALSE;
                } else if (taskConfig.getRequestSchema() != null) {
                    validationEnabled = Boolean.TRUE;
                }
            }

            // --- Populate TaskContextAttr ---
            TaskContextAttr taskCtx = new TaskContextAttr();
            taskCtx.setTaskName(taskName);
            taskCtx.setTaskFamily(taskFamily);
            taskCtx.setControllerName(controllerName);
            taskCtx.setValidationEnabled(validationEnabled);
            taskCtx.setCompiledSchema(compiledSchema);
            exchange.getAttributes().put(TaskContextAttr.TASK_CONTEXT_ATTR, taskCtx);

            log.debug("TaskResolution: resolved task='{}' family='{}' controller='{}' validationEnabled={}",
                    taskName, taskFamily, controllerName, validationEnabled);

            // --- MDC enrichment ---
            String recordId = uriVariables.get("recordId");
            Object recordTypeMeta = route.getMetadata().get("recordType");
            String recordType = recordTypeMeta != null ? recordTypeMeta.toString() : null;

            @SuppressWarnings("unchecked")
            Map<String, String> mdcContext = (Map<String, String>) exchange.getAttributes()
                    .get(MdcContextLifterConfiguration.MDC_CONTEXT_ATTR);
            Map<String, String> enrichedMdc = mdcContext != null ? new HashMap<>(mdcContext) : new HashMap<>();
            enrichedMdc.put("taskFamily", taskFamily);
            enrichedMdc.put("taskName", taskName);
            if (recordId != null) enrichedMdc.put("recordId", recordId);
            if (recordType != null) enrichedMdc.put("recordType", recordType);
            if (kindAlias != null) enrichedMdc.put("kindAlias", kindAlias);

            exchange.getAttributes().put(MdcContextLifterConfiguration.MDC_CONTEXT_ATTR, enrichedMdc);

            return chain.filter(exchange)
                    .contextWrite(ctx -> MdcContextLifterConfiguration.putMdcContext(ctx, enrichedMdc));
        };
    }

    public static class Config {
        // No configuration args — family and controllerName are derived at request time.
    }
}
