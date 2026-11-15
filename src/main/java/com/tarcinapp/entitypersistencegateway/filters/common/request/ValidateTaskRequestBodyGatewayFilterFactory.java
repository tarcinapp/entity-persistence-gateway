package com.tarcinapp.entitypersistencegateway.filters.common.request;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.filter.factory.rewrite.ModifyRequestBodyGatewayFilterFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.ValidationMessage;
import com.tarcinapp.entitypersistencegateway.TaskContextAttr;
import com.tarcinapp.entitypersistencegateway.exceptions.JsonResponseStatusException;
import com.tarcinapp.entitypersistencegateway.helpers.JsonValidationException;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Validates the POST body of an exec/calc task request against the compiled
 * {@link JsonSchema} stored in {@link TaskContextAttr}.
 *
 * <p>Early-exit conditions (checked before buffering the body):</p>
 * <ol>
 *   <li>{@link TaskContextAttr} absent → pass through (defensive; should not occur on a correctly configured route).</li>
 *   <li>{@code validationEnabled == false} → pass through without buffering.</li>
 *   <li>{@code compiledSchema == null} → pass through with a {@code WARN} log entry.</li>
 * </ol>
 *
 * <p>On schema violation returns {@code 422 Unprocessable Entity} with the same
 * structured error shape used by {@code ValidateRequestBodyByKindSchema}.</p>
 *
 * <p>Takes no YAML args.</p>
 */
@Component
@Slf4j
public class ValidateTaskRequestBodyGatewayFilterFactory
        extends AbstractGatewayFilterFactory<ValidateTaskRequestBodyGatewayFilterFactory.Config> {

    @Autowired
    private ModifyRequestBodyGatewayFilterFactory modifyRequestBodyFilterFactory;

    private final ObjectMapper objectMapper;

    public ValidateTaskRequestBodyGatewayFilterFactory(ObjectMapper objectMapper) {
        super(Config.class);
        this.objectMapper = objectMapper;
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {

            TaskContextAttr taskCtx = exchange.getAttribute(TaskContextAttr.TASK_CONTEXT_ATTR);

            // Early exit 1: no task context (defensive)
            if (taskCtx == null) {
                log.debug("ValidateTaskRequestBody: TaskContextAttr absent — pass through");
                return chain.filter(exchange);
            }

            // Early exit 2: validation explicitly disabled
            if (Boolean.FALSE.equals(taskCtx.getValidationEnabled())) {
                log.debug("ValidateTaskRequestBody: validation disabled for task '{}:{}' — pass through",
                        taskCtx.getTaskFamily(), taskCtx.getTaskName());
                return chain.filter(exchange);
            }

            // Early exit 3: no compiled schema (task declared but no requestSchema)
            if (taskCtx.getCompiledSchema() == null) {
                log.warn("ValidateTaskRequestBody: no compiled schema for task '{}:{}' — pass through",
                        taskCtx.getTaskFamily(), taskCtx.getTaskName());
                return chain.filter(exchange);
            }

            // Buffer and validate
            return modifyRequestBodyFilterFactory
                    .apply(new ModifyRequestBodyGatewayFilterFactory.Config()
                            .setRewriteFunction(String.class, String.class, (ex, payload) ->
                                    validatePayload(exchange, payload, taskCtx.getCompiledSchema())))
                    .filter(exchange, chain);
        };
    }

    private Mono<String> validatePayload(ServerWebExchange exchange, String payload, JsonSchema schema) {
        try {
            JsonNode requestJsonNode = objectMapper.readTree(payload);
            Set<ValidationMessage> errors = schema.validate(requestJsonNode);

            if (!errors.isEmpty()) {
                log.debug("ValidateTaskRequestBody: validation errors found");

                // Deduplicate errors (same approach as ValidateRequestBodyByKindSchema)
                Map<String, ValidationMessage> uniqueErrorsMap = errors.stream()
                        .collect(Collectors.toMap(
                                vm -> vm.getCode() + "|" + vm.getEvaluationPath().toString()
                                        + "|" + vm.getMessage(),
                                vm -> vm,
                                (existing, replacement) -> existing,
                                LinkedHashMap::new));

                Set<ValidationMessage> uniqueErrors = uniqueErrorsMap.values().stream()
                        .collect(Collectors.toCollection(LinkedHashSet::new));

                return handleValidationError(new JsonValidationException(uniqueErrors));
            }

            log.debug("ValidateTaskRequestBody: payload valid");
            return Mono.just(payload);

        } catch (JsonProcessingException e) {
            log.error("ValidateTaskRequestBody: invalid JSON body", e);
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid JSON body", e));
        }
    }

    private Mono<String> handleValidationError(JsonValidationException jve) {
        try {
            String errorJson = objectMapper.writeValueAsString(createErrorResponse(jve));
            return Mono.error(new JsonResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, errorJson));
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize task validation error response", ex);
            return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to process validation errors", ex));
        }
    }

    private ObjectNode createErrorResponse(JsonValidationException jve) {
        ArrayNode detailsArray = objectMapper.createArrayNode();
        for (ValidationMessage vm : jve.getErrors()) {
            ObjectNode detailNode = objectMapper.createObjectNode();
            detailNode.put("code", vm.getCode());
            detailNode.put("field", vm.getEvaluationPath().toString());
            detailNode.put("message", vm.getMessage());
            detailsArray.add(detailNode);
        }

        ObjectNode errorNode = objectMapper.createObjectNode();
        errorNode.put("name", "UnprocessableEntityError");
        errorNode.put("statusCode", HttpStatus.UNPROCESSABLE_ENTITY.value());
        errorNode.put("message", "The request is not valid.");
        errorNode.put("code", "GATEWAY-UNPROCESSABLE-ENTITY");
        errorNode.set("details", detailsArray);

        ObjectNode responseJson = objectMapper.createObjectNode();
        responseJson.set("error", errorNode);
        return responseJson;
    }

    public static class Config {
        // No configuration args.
    }
}
