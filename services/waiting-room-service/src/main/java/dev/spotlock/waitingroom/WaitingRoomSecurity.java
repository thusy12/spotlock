package dev.spotlock.waitingroom;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class WaitingRoomSecurity {
    @Bean
    SecurityFilterChain routes(HttpSecurity http) throws Exception {
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(WaitingRoomSecurity::permissions);
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/public/sales/*/queue").permitAll()
                        .requestMatchers(HttpMethod.GET, "/public/sales/*/queue/*").permitAll()
                        .requestMatchers("/sales", "/sales/*").hasAuthority("MANAGE_SALES")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(auth -> auth.jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
                .build();
    }

    private static Collection<GrantedAuthority> permissions(Jwt jwt) {
        if (!"spotlock-web".equals(jwt.getClaims().get("azp"))
                || !(jwt.getClaims().get("realm_access") instanceof Map<?, ?> realm)
                || !(realm.get("roles") instanceof Collection<?> roles)
                || !(roles.contains("OWNER") || roles.contains("MANAGER"))
                || !(jwt.getClaims().get("tenant_id") instanceof String tenant)) {
            return List.of();
        }
        try {
            return UUID.fromString(tenant).toString().equalsIgnoreCase(tenant)
                    ? List.of(new SimpleGrantedAuthority("MANAGE_SALES")) : List.of();
        } catch (IllegalArgumentException invalid) {
            return List.of();
        }
    }
}
