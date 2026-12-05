package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@SpringBootTest
@Testcontainers
class CheckoutOrderIT {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private CheckoutController checkout;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private BookingHoldClient booking;

    @Test
    void storesAuthoritativePricesAndCreatesOnlyOneOrderForTheHold() {
        var holdId = UUID.randomUUID();
        var tenantId = UUID.randomUUID();
        var request = new CheckoutController.Request(holdId,
                new CheckoutController.Customer("Ada", "ada@example.com", null),
                List.of(new CheckoutController.TierRequest("Standard", 2)));
        when(booking.find(holdId)).thenReturn(new BookingHoldClient.Hold(tenantId, UUID.randomUUID(), 2,
                Instant.now().plusSeconds(120), List.of(new BookingHoldClient.PriceTier("Standard",
                new BookingHoldClient.Price(new BigDecimal("12.50"), "LKR")))));

        var order = checkout.create(request).getBody();
        assertThat(order).isNotNull();
        assertThat(order.status().name()).isEqualTo("PENDING_PAYMENT");
        assertThat(order.total()).isEqualByComparingTo("25.00");
        assertThat(jdbc.queryForMap("""
                SELECT tenant_id, status, tier_snapshot -> 0 ->> 'unitPrice' AS unit_price
                FROM checkout_order WHERE hold_id = ?
                """, holdId)).containsEntry("tenant_id", tenantId)
                .containsEntry("status", "PENDING_PAYMENT")
                .containsEntry("unit_price", "12.50");
        assertThatThrownBy(() -> checkout.create(request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("409");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM checkout_order WHERE hold_id = ?",
                Long.class, holdId)).isEqualTo(1L);
    }
}
