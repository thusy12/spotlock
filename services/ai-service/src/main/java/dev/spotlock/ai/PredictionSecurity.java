package dev.spotlock.ai;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class PredictionSecurity {
    private static final Set<String> MANAGERS = Set.of("OWNER", "MANAGER");
    private static final Set<String> STAFF = Set.of("OWNER", "MANAGER", "STAFF");

    @Bean
    SecurityFilterChain predictions(HttpSecurity http) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.POST, "/mcp").permitAll()
                        .requestMatchers(HttpMethod.GET, "/mcp").permitAll()
                        .requestMatchers(HttpMethod.POST, "/assistant/messages")
                        .access((auth, ctx) -> new AuthorizationDecision(allowed(auth.get().getPrincipal(), MANAGERS)))
                        .requestMatchers(HttpMethod.GET, "/internal/waitlist-estimates", "/usage/ai")
                        .access((auth, ctx) -> new AuthorizationDecision(allowed(auth.get().getPrincipal(), MANAGERS)))
                        .requestMatchers(HttpMethod.GET, "/predictions/no-show")
                        .access((auth, ctx) -> new AuthorizationDecision(allowed(auth.get().getPrincipal(), STAFF)))
                        .requestMatchers(HttpMethod.POST, "/predictions/{id}/decision")
                        .access((auth, ctx) -> new AuthorizationDecision(allowed(auth.get().getPrincipal(), STAFF)))
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults())).build();
    }

    static boolean allowed(Object principal, Set<String> permitted) {
        return principal instanceof Jwt jwt && "spotlock-web".equals(jwt.getClaims().get("azp"))
                && jwt.getSubject() != null && !jwt.getSubject().isBlank()
                && jwt.getClaims().get("realm_access") instanceof Map<?, ?> access
                && access.get("roles") instanceof Collection<?> roles
                && roles.stream().anyMatch(role -> role instanceof String && permitted.contains(role))
                && jwt.getClaims().get("tenant_id") instanceof String tenant
                && tenant.matches("(?i)[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}");
    }

    static UUID tenant(Jwt jwt) {
        return UUID.fromString(jwt.getClaimAsString("tenant_id"));
    }
}
