package dev.spotlock.gateway;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

@Component
class AdmissionFilter implements GlobalFilter, Ordered {
    private static final PathPattern SALE = PathPatternParser.defaultInstance.parse("/public/{slug}/sales/{sale}/holds");
    private static final PathPattern NORMAL = PathPatternParser.defaultInstance.parse("/public/{slug}/holds");
    private final NimbusJwtDecoder decoder;

    AdmissionFilter(@Value("${SPOTLOCK_ADMISSION_SECRET:}") String secret) {
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        decoder = key.length < 32 ? null :
                NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256")).build();
    }

    @Override
    public int getOrder() {
        return -5;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        var request = exchange.getRequest();
        var path = request.getPath().pathWithinApplication();
        var match = SALE.matchAndExtract(path);
        var tokens = request.getHeaders().get("X-Admission-Token");
        if (request.getMethod() != HttpMethod.POST || (match == null && (tokens == null || !NORMAL.matches(path)))) {
            return chain.filter(exchange);
        }
        String sale = match == null ? null : match.getUriVariables().get("sale");
        if (tokens != null && tokens.size() == 1 && valid(tokens.getFirst(), sale)) {
            return chain.filter(exchange);
        }
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        byte[] body = """
                {"title":"Forbidden","status":403,"detail":"Join the waiting room for a valid admission pass."}
                """.getBytes(StandardCharsets.UTF_8);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body)));
    }

    private boolean valid(String pass, String sale) {
        if (decoder == null || pass.isBlank()) {
            return false;
        }
        try {
            var jwt = decoder.decode(pass);
            return "https://waiting-room.spotlock.invalid".equals(jwt.getClaimAsString("iss"))
                    && jwt.getAudience() != null && jwt.getAudience().contains("spotlock-holds")
                    && jwt.getExpiresAt() != null && jwt.getExpiresAt().isAfter(Instant.now())
                    && jwt.getSubject() != null && jwt.hasClaim("sale")
                    && (sale == null || sale.equals(jwt.getClaimAsString("sale")));
        } catch (JwtException | IllegalArgumentException invalid) {
            return false;
        }
    }
}
