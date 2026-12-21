package dev.spotlock.gateway;

import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class GatewaySecurity {
    @Bean
    SecurityWebFilterChain gatewaySecurityFilterChain(ServerHttpSecurity http, CorsConfigurationSource cors) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .cors(spec -> spec.configurationSource(cors))
                .authorizeExchange(routes -> routes
                        .pathMatchers(HttpMethod.GET, "/public/waitlist-offers/*", "/public/orders/*", "/public/orders/*/cancel", "/public/*/slots/*/seats", "/public/*/slots/*/seat-events",
                                "/public/*/offerings", "/public/*/offerings/*/availability",
                                "/booking/v3/api-docs", "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml",
                                "/swagger-ui.html", "/swagger-ui/**", "/webjars/**").permitAll()
                        .pathMatchers(HttpMethod.POST, "/public/*/waitlist", "/public/waitlist-offers/*/accept",
                                "/public/*/sales/*/holds", "/public/*/holds", "/public/orders", "/public/orders/*/cancel", "/public/orders/*/attendance", "/webhooks/stripe").permitAll()
                        .pathMatchers(HttpMethod.POST, "/public/sales/*/queue").permitAll()
                        .pathMatchers(HttpMethod.GET, "/public/sales/*/queue/*").permitAll()
                        .pathMatchers("/sales", "/sales/*", "/sales/*/stats").authenticated()
                        .pathMatchers(HttpMethod.POST, "/mcp").permitAll()
                        .pathMatchers(HttpMethod.GET, "/mcp").permitAll()
                        .pathMatchers(HttpMethod.POST, "/assistant/messages").authenticated()
                        // Booking authenticates X-API-Key on these two read-only routes.
                        .pathMatchers(HttpMethod.GET, "/api/slots", "/api/slots/*/waitlist").permitAll()
                        .pathMatchers("/reports/*", "/usage/*", "/tenant/plan", "/webhook-subscriptions",
                                "/webhook-subscriptions/*", "/webhook-deliveries", "/webhook-deliveries/*/replay").authenticated()
                        .pathMatchers("/api-keys", "/api-keys/*").authenticated()
                        .pathMatchers(HttpMethod.GET, "/suggestions", "/predictions/no-show").authenticated()
                        .pathMatchers(HttpMethod.POST, "/suggestions/*/apply", "/predictions/*/decision").authenticated()
                        .pathMatchers("/check-ins", "/check-ins/manifest", "/orders", "/orders/walk-in", "/orders/*/remind", "/orders/*/resend", "/orders/*/cancel", "/tenant", "/tenants", "/venues", "/venues/**", "/offerings",
                                "/offerings/**", "/slots", "/slots/**").authenticated()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults()))
                .build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${spotlock.gateway.allowed-origins:http://localhost:5173}") String origins) {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(Arrays.stream(origins.split(",")).map(String::trim).filter(value -> !value.isEmpty()).toList());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Correlation-Id", "X-Order-Token", "X-Offer-Token", "X-Admission-Token"));
        cors.setExposedHeaders(List.of("Location", "X-Order-Token", "X-Correlation-Id", "X-RateLimit-Remaining"));
        cors.setMaxAge(3600L);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }
}
