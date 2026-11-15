package com.tarcinapp.entitypersistencegateway.filters.common.request;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.redisson.api.RLockReactive;
import org.redisson.api.RedissonReactiveClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilter;
import org.springframework.cloud.gateway.filter.factory.AbstractGatewayFilterFactory;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Mono;

/**
 * Gateway filter that acquires a distributed Redis lock scoped to
 * {@code {recordId}:{taskName}} for exec task routes.
 *
 * <p>Lock key format: {@code {appShortcode}:lock-on-exec-task:{recordId}:{taskName}}</p>
 *
 * <p>This isolates concurrent invocations of the <em>same</em> exec task on the
 * same record without blocking different tasks on the same record or standard
 * PATCH/PUT operations (which use a separate {@code AcquireLockForUpdate} key).</p>
 *
 * <p>Returns {@code 423 Locked} if the lock cannot be acquired within
 * {@code waitTime}, consistent with {@link AcquireLockForUpdate}.</p>
 *
 * <p>Must <strong>not</strong> appear on calc route filter chains.</p>
 */
@Component
@Slf4j
public class AcquireLockForExecTaskGatewayFilterFactory
        extends AbstractGatewayFilterFactory<AcquireLockForExecTaskGatewayFilterFactory.Config> {

    @Autowired
    RedissonReactiveClient redissonReactiveClient;

    @Value("${app.shortcode:tarcinapp}")
    private String appShortcode;

    public AcquireLockForExecTaskGatewayFilterFactory() {
        super(Config.class);
    }

    @Override
    public GatewayFilter apply(Config config) {
        return (exchange, chain) -> {
            Map<String, String> uriVariables = ServerWebExchangeUtils.getUriTemplateVariables(exchange);
            String recordId = uriVariables.get("recordId");
            String taskName = uriVariables.get("taskName");

            if (recordId == null || recordId.isEmpty()) {
                log.warn("AcquireLockForExecTask: no recordId found in URI variables — skipping lock acquisition");
                return chain.filter(exchange);
            }

            if (taskName == null || taskName.isEmpty()) {
                log.warn("AcquireLockForExecTask: no taskName found in URI variables — skipping lock acquisition");
                return chain.filter(exchange);
            }

            String lockKey = appShortcode + ":lock-on-exec-task:" + recordId + ":" + taskName;
            final long virtualThreadId = ThreadLocalRandom.current().nextLong();

            long waitMillis  = config.getWaitTime()  != null ? config.getWaitTime().toMillis()  : 3000;
            long leaseMillis = config.getLeaseTime() != null ? config.getLeaseTime().toMillis() : 30000;

            final RLockReactive lock = redissonReactiveClient.getLock(lockKey);

            log.debug("AcquireLockForExecTask: attempting to acquire lock for record='{}' task='{}'",
                    recordId, taskName);

            return lock.tryLock(waitMillis, leaseMillis, TimeUnit.MILLISECONDS, virtualThreadId)
                    .flatMap(acquired -> {
                        if (!acquired) {
                            log.warn("AcquireLockForExecTask: locked — record='{}' task='{}'", recordId, taskName);
                            return Mono.error(new ResponseStatusException(HttpStatus.LOCKED,
                                    "Task '" + taskName + "' on record '" + recordId
                                            + "' is currently locked by another request"));
                        }
                        log.debug("AcquireLockForExecTask: lock acquired for record='{}' task='{}'",
                                recordId, taskName);
                        return chain.filter(exchange);
                    })
                    .doFinally(signalType -> {
                        lock.unlock(virtualThreadId)
                                .doOnError(e -> log.warn(
                                        "AcquireLockForExecTask: error unlocking record='{}' task='{}': {}",
                                        recordId, taskName, e.getMessage()))
                                .subscribe();
                    });
        };
    }

    @Data
    public static class Config {
        /** Supports '3s', '500ms' in YAML. */
        private Duration waitTime;
        /** Supports '30s' in YAML. */
        private Duration leaseTime;
    }
}
