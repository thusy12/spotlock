package dev.spotlock.gateway;

import java.security.Principal;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
class RequestMetadata {
    private static final String CORRELATION_ID = "X-Correlation-Id";
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    WebFilter correlationIdFilter() {
        return (exchange, chain) -> {
            String incoming = exchange.getRequest().getHeaders().getFirst(CORRELATION_ID);
            String id = incoming != null && VALID_ID.matcher(incoming).matches()
                    ? incoming : UUID.randomUUID().toString();
            var request = exchange.getRequest().mutate().headers(headers -> headers.set(CORRELATION_ID, id)).build();
            exchange.getResponse().beforeCommit(() -> {
                exchange.getResponse().getHeaders().set(CORRELATION_ID, id);
                return Mono.empty();
            });
            return chain.filter(exchange.mutate().request(request).build());
        };
    }

    private final boolean behindProxy;

    RequestMetadata(@Value("${SPOTLOCK_TRUST_PROXY:false}") boolean behindProxy) {
        this.behindProxy = behindProxy;
    }

    String address(ServerWebExchange exchange) {
        var peer = behindProxy ? XForwardedRemoteAddressResolver.maxTrustedIndex(1).resolve(exchange)
                : exchange.getRequest().getRemoteAddress();
        return peer == null ? "ip:unknown" : "ip:" + peer.getHostString();
    }

    @Bean
    KeyResolver gatewayKeyResolver() {
        return exchange -> exchange.<Principal>getPrincipal()
                .filter(principal -> !(principal instanceof AnonymousAuthenticationToken))
                .map(principal -> "user:" + principal.getName())
                .switchIfEmpty(Mono.fromSupplier(() -> address(exchange)));
    }
}
