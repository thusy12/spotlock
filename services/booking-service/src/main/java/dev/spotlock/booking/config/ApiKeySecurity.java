package dev.spotlock.booking.config;

import java.io.IOException;

import dev.spotlock.booking.adapter.out.persistence.ApiKeyStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods = false)
class ApiKeySecurity {
    @Bean
    @Order(1)
    SecurityFilterChain businessReads(HttpSecurity http, ApiKeyStore keys) throws Exception {
        return http.securityMatcher("/internal/api-key", "/api/slots", "/api/slots/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new KeyFilter(keys), AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.GET, "/internal/api-key").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/slots", "/api/slots/{id}").hasAuthority(ApiKeyStore.SESSIONS)
                        .requestMatchers(HttpMethod.GET, "/api/slots/{id}/waitlist").hasAuthority(ApiKeyStore.WAITLIST)
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, ex) ->
                                BookingSecurity.writeProblem(res, 401, "Unauthorized", "A valid API key is required."))
                        .accessDeniedHandler((req, res, ex) ->
                                BookingSecurity.writeProblem(res, 403, "Forbidden", "Missing API key scope.")))
                .build();
    }

    private static final class KeyFilter extends OncePerRequestFilter {
        private final ApiKeyStore keys;

        KeyFilter(ApiKeyStore keys) {
            this.keys = keys;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            var headers = request.getHeaders("X-API-Key");
            if (headers.hasMoreElements()) {
                var token = headers.nextElement();
                if (!headers.hasMoreElements()) {
                    keys.authenticate(token).ifPresent(access -> {
                        var authorities = access.scopes().stream().map(SimpleGrantedAuthority::new).toList();
                        var context = SecurityContextHolder.createEmptyContext();
                        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(access, null, authorities));
                        SecurityContextHolder.setContext(context);
                    });
                }
            }
            chain.doFilter(request, response);
        }
    }
}
