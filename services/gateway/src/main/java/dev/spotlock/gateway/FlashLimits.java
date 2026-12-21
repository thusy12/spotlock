package dev.spotlock.gateway;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.getUriTemplateVariables;

@Component
class FlashLimits implements GlobalFilter, Ordered {
    private static final DefaultRedisScript<Long> BLOCKED = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            return redis.call('HINCRBY', KEYS[1], 'blocked', 1)
            """, Long.class);

    private final RedisRateLimiter limiter;
    private final RequestMetadata metadata;
    private final ReactiveStringRedisTemplate redis;

    FlashLimits(RedisRateLimiter limiter, RequestMetadata metadata, ReactiveStringRedisTemplate redis) {
        this.limiter = limiter;
        this.metadata = metadata;
        this.redis = redis;
    }

    @Override
    public int getOrder() {
        return -6;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Route route = exchange.getRequiredAttribute(GATEWAY_ROUTE_ATTR);
        if (!List.of("sale-queue", "sale-holds").contains(route.getId())) {
            return chain.filter(exchange);
        }
        countRejections(exchange);
        // The route limiter already charges the principal, or the IP for anonymous guests.
        return exchange.<Principal>getPrincipal()
                .filter(p -> !(p instanceof AnonymousAuthenticationToken))
                .flatMap(p -> limiter.isAllowed(route.getId(), metadata.address(exchange)))
                .map(response -> response.isAllowed())
                .defaultIfEmpty(true)
                .flatMap(allowed -> {
                    if (allowed) {
                        return chain.filter(exchange);
                    }
                    exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
                    return exchange.getResponse().setComplete();
                });
    }

    private void countRejections(ServerWebExchange exchange) {
        String sale = getUriTemplateVariables(exchange).get("saleId");
        if (sale == null) {
            return;
        }
        var response = exchange.getResponse();
        response.beforeCommit(() -> {
            if (response.getStatusCode() != HttpStatus.TOO_MANY_REQUESTS) {
                return Mono.empty();
            }
            response.getHeaders().set("Retry-After", "1");
            try {
                String key = "spotlock:sale:{" + UUID.fromString(sale) + "}";
                return redis.execute(BLOCKED, List.of(key)).then().onErrorResume(error -> Mono.empty());
            } catch (IllegalArgumentException invalidId) {
                return Mono.empty();
            }
        });
    }
}
