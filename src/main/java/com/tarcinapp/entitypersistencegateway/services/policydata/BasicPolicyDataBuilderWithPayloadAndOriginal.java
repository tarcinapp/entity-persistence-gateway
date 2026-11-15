package com.tarcinapp.entitypersistencegateway.services.policydata;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

import com.tarcinapp.entitypersistencegateway.auth.PolicyData;
import com.tarcinapp.entitypersistencegateway.services.OriginalRecordFetcher;

import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Basic policy data builder for routes that have request payloads and also
 * require fetching the original record (e.g., updateById, replaceById, exec/calc tasks).
 */
@Slf4j
@Component("basicPolicyDataBuilderWithPayloadAndOriginal")
public class BasicPolicyDataBuilderWithPayloadAndOriginal extends AbstractPolicyDataBuilder {

    @Autowired
    private OriginalRecordFetcher originalRecordFetcher;

    @Autowired
    private PayloadExtractor payloadExtractor;

    @Override
    public Mono<Void> buildPolicyData(PolicyData policyData, ServerWebExchange exchange, GatewayFilterChain chain) {
        populateCommonData(policyData, exchange);

        ServerHttpRequest request = exchange.getRequest();
        Map<String, String> uriVariables = ServerWebExchangeUtils.getUriTemplateVariables(exchange);
        String recordId = uriVariables.get("recordId");

        // taskName is a URI template variable on exec/calc routes; null on standard CRUD routes.
        String taskName = uriVariables.get("taskName");
        policyData.setTaskName(taskName);

        // taskFamily is a fixed literal path segment, not a URI variable.
        // Read it from the matched route's metadata instead.
        if (taskName != null) {
            Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
            if (route != null) {
                Object taskFamilyMeta = route.getMetadata().get("taskFamily");
                if (taskFamilyMeta != null) {
                    policyData.setTaskFamily(taskFamilyMeta.toString());
                }
            }
        }

        log.debug("Building policy data with payload and original for {} {}", request.getMethod(), request.getPath());

        // Fetch original record first, then extract payload
        return originalRecordFetcher.fetchAndAttach(policyData, exchange, recordId)
                .then(payloadExtractor.extractAndAttachPayload(policyData, exchange, chain));
    }
}
