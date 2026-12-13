package com.tarcinapp.entitypersistencegateway.filters.common.request;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tarcinapp.entitypersistencegateway.TaskContextAttr;
import com.tarcinapp.entitypersistencegateway.auth.IAuthorizationClient;
import com.tarcinapp.entitypersistencegateway.auth.PolicyData;
import com.tarcinapp.entitypersistencegateway.auth.PolicyResult;
import com.tarcinapp.entitypersistencegateway.services.JwtAuthenticationService;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

@Component
@Slf4j
public class AuthorizeRequest extends AbstractGatewayFilterFactory<AuthorizeRequest.Config> {

    /** Token pattern inside policyName — matches {key} placeholders. */
    private static final Pattern TOKEN_PATTERN = Pattern.compile("\\{([^}]+)}");

    @Autowired
    private JwtAuthenticationService jwtAuthenticationService;

    @Autowired
    IAuthorizationClient authorizationClient;

    private final ObjectMapper objectMapper;

    public AuthorizeRequest(ObjectMapper objectMapper) {
        super(Config.class);
        this.objectMapper = objectMapper;
    }

    @Override
    public GatewayFilter apply(Config config) {

        return (exchange, chain) -> {

            log.debug("Authorization filter is started. Policy name: {}", config.getPolicyName());

            // If auth provider is not configured, the firewall is open; allow the request
            if (!jwtAuthenticationService.isConfigured()) {
                log.warn("Authentication provider is not configured. This request won't be authorized.");
                return chain.filter(exchange);
            }

            return this.filter(config, exchange, chain);
        };
    }

    private Mono<Void> filter(Config config, ServerWebExchange exchange, GatewayFilterChain chain) {
        PolicyData policyInquiryData;

        try {
            policyInquiryData = getPolicyInquriyData(exchange);
        } catch (CloneNotSupportedException e) {
            return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Policy data cloning failed"));
        }

        // Step 1: resolve {token} placeholders in policyName from URI template variables
        String resolvedPolicyName = resolvePolicyName(config.getPolicyName(), exchange);
        policyInquiryData.setPolicyName(resolvedPolicyName);

        // Step 2: TaskResolution (which runs before AuthorizeRequest in the filter chain)
        // places TaskContextAttr in the exchange on exec/calc routes. Its presence is the
        // authoritative signal that this is a task route — no string parsing needed.
        TaskContextAttr taskCtx = exchange.getAttribute(TaskContextAttr.TASK_CONTEXT_ATTR);

        return this.queryOpaWithFallback(policyInquiryData, resolvedPolicyName, taskCtx)
            // ERROR HANDLING SCOPE:
            // This onErrorResume ONLY catches errors occurring during the Policy Execution (e.g. OPA down, Network error).
            // It does NOT catch errors from downstream filters (chain.filter) because they happen in the flatMap below.
            .onErrorResume(e -> {
                log.error("Authorization check failed (PEP error): {}", e.getMessage(), e);
                return Mono.error(new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Authorization System Failure"));
            })
            .flatMap(authorized -> {
                if (Boolean.TRUE.equals(authorized)) {
                    log.debug("PEP authorized the request.");
                    // Forward to the next filter in the chain.
                    // Errors occurring here or downstream will bubble up to the Global Exception Handler.
                    return chain.filter(exchange);
                }

                log.debug("PEP denied the request. Returning 403 Forbidden.");
                return Mono.error(new ResponseStatusException(HttpStatus.FORBIDDEN, "Access Denied by Policy"));
            });
    }

    /**
     * Queries OPA with the resolved policy path. If OPA returns {@code undefined}
     * (empty Mono) and {@code taskCtx} is non-null (TaskResolution confirmed this is
     * a task route), automatically re-queries the family {@code default} policy.
     * If the fallback also returns {@code undefined}, the request is denied (403).
     *
     * <p>For non-task routes an undefined result now returns 403 (changed from prior NPE/500).</p>
     */
    private Mono<Boolean> queryOpaWithFallback(PolicyData policyData, String resolvedPolicyName,
            TaskContextAttr taskCtx) {

        if (log.isDebugEnabled()) {
            try {
                String policyDataStr = objectMapper.writeValueAsString(policyData);
                log.trace("Policy data prepared: {}", policyDataStr);
            } catch (JsonProcessingException e) {
                log.debug("Unable to serialize policy data to JSON string.", e);
            }
        }

        log.debug("Sending policy data to OPA. Policy: {}", resolvedPolicyName);

        return authorizationClient.executePolicy(policyData)
                .flatMap((PolicyResult result) -> Mono.just(result.isAllow()))
                .switchIfEmpty(Mono.defer(() -> handleUndefined(policyData, resolvedPolicyName, taskCtx)));
    }

    /**
     * Called when OPA returns an empty Mono (undefined policy).
     *
     * <p>If {@code taskCtx} is present this is a task route: derive the fallback path
     * using the task family and name already resolved by
     * {@link TaskResolutionGatewayFilterFactory} — no regex or string parsing required.</p>
     *
     * <p>If {@code taskCtx} is absent this is a non-task route with a missing policy
     * — deny (403).</p>
     */
    private Mono<Boolean> handleUndefined(PolicyData originalPolicyData, String resolvedPolicyName,
            TaskContextAttr taskCtx) {

        if (taskCtx == null) {
            // Non-task route with missing policy → deny (changed from prior NPE/500 behaviour)
            log.warn("OPA returned undefined for non-task policy path '{}' — denying (403)", resolvedPolicyName);
            return Mono.just(false);
        }

        // Build the fallback path by replacing the specific task-name segment with "default".
        // taskCtx fields come directly from TaskResolution — exact strings, no parsing needed.
        String taskFamily = taskCtx.getTaskFamily();
        String taskName   = taskCtx.getTaskName();
        String fallbackPolicyName = resolvedPolicyName.replace(
                "/" + taskFamily + "/" + taskName + "/policy",
                "/" + taskFamily + "/default/policy");

        log.debug("OPA returned undefined for task policy '{}' — retrying with fallback '{}'",
                resolvedPolicyName, fallbackPolicyName);

        PolicyData fallbackData = originalPolicyData.clone();
        fallbackData.setPolicyName(fallbackPolicyName);

        return authorizationClient.executePolicy(fallbackData)
                .flatMap((PolicyResult result) -> Mono.just(result.isAllow()))
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("OPA returned undefined for fallback policy '{}' — denying (403)", fallbackPolicyName);
                    return Mono.just(false);
                }));
    }

    /**
     * Resolves {@code {key}} placeholders in {@code policyName} using the URI
     * template variables captured by the matched {@code Path} predicate.
     *
     * <p>Static {@code policyName} values (no placeholders) are returned unchanged.</p>
     *
     * @throws ResponseStatusException 500 if a placeholder key is not in the URI variables map
     */
    private String resolvePolicyName(String policyName, ServerWebExchange exchange) {
        if (policyName == null || !policyName.contains("{")) {
            return policyName;
        }

        Map<String, String> uriVariables = ServerWebExchangeUtils.getUriTemplateVariables(exchange);
        StringBuffer sb = new StringBuffer();
        Matcher m = TOKEN_PATTERN.matcher(policyName);
        while (m.find()) {
            String key = m.group(1);
            String value = uriVariables.get(key);
            if (value == null) {
                log.error("AuthorizeRequest: policyName '{}' contains placeholder {{}} but URI variable '{}' is absent",
                        policyName, key, key);
                throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Internal routing error: policyName placeholder {" + key + "} has no matching URI variable");
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private PolicyData getPolicyInquriyData(ServerWebExchange exchange) throws CloneNotSupportedException {
        PolicyData policyInquiryData = exchange.getAttribute(PolicyData.POLICY_INQUIRY_DATA_ATTR);
        if (policyInquiryData == null) {
            throw new CloneNotSupportedException("Policy data not found in attributes");
        }
        return (PolicyData) policyInquiryData.clone();
    }

    @Data
    public static class Config {
        private String policyName;
    }
}