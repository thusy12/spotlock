package dev.spotlock.booking.config;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class BookingSecurity {
    @Bean
    SecurityFilterChain bookingFilterChain(HttpSecurity http) throws Exception {
        var bearerEntryPoint = new BearerTokenAuthenticationEntryPoint();
        var jwtConverter = new JwtAuthenticationConverter();
        jwtConverter.setJwtGrantedAuthoritiesConverter(BookingSecurity::authorities);

        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml").permitAll()
                        .requestMatchers(HttpMethod.GET, "/public/{tenantSlug}/slots/{slot}/seats", "/public/{tenantSlug}/offerings",
                                "/public/{tenantSlug}/offerings/{id}/availability").permitAll()
                        .requestMatchers(HttpMethod.POST, "/public/{tenantSlug}/sales/{sale}/holds",
                                "/public/{tenantSlug}/holds", "/public/{tenantSlug}/waitlist",
                                "/public/waitlist-offers/{id}/accept").permitAll()
                        .requestMatchers(HttpMethod.GET, "/public/waitlist-offers/{id}").permitAll()
                        .requestMatchers("/internal/notifications/{tenant}/sessions/{slot}",
                                "/internal/notifications/{tenant}/offers/{id}").permitAll()
                        .requestMatchers(HttpMethod.GET, "/internal/holds/{id}").hasAuthority("CHECKOUT_HOLD_READ")
                        .requestMatchers("/internal/offerings/*/sales/*").hasAnyRole("OWNER", "MANAGER")
                        .requestMatchers("/webhook-subscriptions", "/webhook-subscriptions/**",
                                "/webhook-deliveries", "/webhook-deliveries/**").hasRole("OWNER")
                        .requestMatchers("/api-keys", "/api-keys/{id}", "/tenant", "/tenant/**", "/tenants").hasRole("OWNER")
                        .requestMatchers(HttpMethod.GET, "/internal/sales/*/sold", "/slots", "/slots/**").hasAnyRole("OWNER", "MANAGER", "STAFF")
                        .requestMatchers(HttpMethod.GET, "/suggestions", "/reports/refills").hasAnyRole("OWNER", "MANAGER")
                        .requestMatchers(HttpMethod.POST, "/suggestions/{id}/apply").hasAnyRole("OWNER", "MANAGER")
                        .requestMatchers("/venues", "/venues/**", "/resources", "/resources/**",
                                "/offerings", "/offerings/**", "/slots", "/slots/**").hasAnyRole("OWNER", "MANAGER")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter))
                        .authenticationEntryPoint((request, response, exception) -> {
                            bearerEntryPoint.commence(request, response, exception);
                            writeProblem(response, 401, "Unauthorized", "A valid access token is required.");
                        })
                        .accessDeniedHandler((request, response, exception) ->
                                writeProblem(response, 403, "Forbidden", "You do not have permission for this request.")));
        return http.build();
    }

    private static Collection<GrantedAuthority> authorities(Jwt jwt) {
        if ("order-service".equals(jwt.getClaims().get("azp"))
                && jwt.getAudience() != null && jwt.getAudience().contains("booking-service")) {
            return List.of(new SimpleGrantedAuthority("CHECKOUT_HOLD_READ"));
        }
        if (!"spotlock-web".equals(jwt.getClaims().get("azp")) || TenantContext.from(jwt).isEmpty()
                || !(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realmAccess)
                || !(realmAccess.get("roles") instanceof Collection<?> roles)) {
            return List.of();
        }

        return roles.stream()
                .filter(role -> "OWNER".equals(role) || "MANAGER".equals(role) || "STAFF".equals(role))
                .<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
    }

    static void writeProblem(HttpServletResponse response, int status, String title, String detail)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write("""
                {"type":"about:blank","title":"%s","status":%d,"detail":"%s"}
                """.formatted(title, status, detail));
    }
}
