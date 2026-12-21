package dev.spotlock.order.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class OrderSecurity {
    @Bean
    SecurityFilterChain orderFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes
                        .requestMatchers(HttpMethod.POST, "/public/orders", "/public/orders/{id}/cancel", "/public/orders/{id}/attendance", "/webhooks/stripe").permitAll()
                        .requestMatchers(HttpMethod.GET, "/public/orders/{id}", "/public/orders/{id}/cancel").permitAll()
                        .requestMatchers("/internal/confirmations/{tenant}/{order}",
                                "/internal/confirmations/{tenant}/{order}/{kind}").permitAll()
                        .requestMatchers(HttpMethod.GET, "/reports/sales", "/usage/orders")
                        .access((auth, ctx) -> new org.springframework.security.authorization.AuthorizationDecision(
                                auth.get().getPrincipal() instanceof org.springframework.security.oauth2.jwt.Jwt jwt
                                && dev.spotlock.order.checkout.SalesReportController.permitted(jwt)))
                        .requestMatchers("/check-ins", "/check-ins/manifest", "/orders", "/orders/walk-in", "/orders/{id}/remind", "/orders/{id}/resend", "/orders/{id}/cancel").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(server -> server.jwt(Customizer.withDefaults()))
                .build();
    }
}
