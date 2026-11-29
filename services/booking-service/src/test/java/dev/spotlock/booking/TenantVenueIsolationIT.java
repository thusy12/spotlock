package dev.spotlock.booking;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class TenantVenueIsolationIT {
    private static final UUID TENANT_A = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-4000-8000-000000000002");

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.username", POSTGRES::getUsername);
        properties.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private JwtDecoder decoder;

    @Test
    void anotherBusinessCannotReadVenueEvenWithoutSqlTenantFilter() throws Exception {
        when(decoder.decode("owner-a")).thenReturn(owner("owner-a", TENANT_A));
        when(decoder.decode("owner-b")).thenReturn(owner("owner-b", TENANT_B));
        createBusiness("owner-a", "business-a");
        createBusiness("owner-b", "business-b");

        String venuePath = mvc.perform(post("/venues").header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Studio","address":"1 Main Street","timeZone":"Asia/Colombo"}
                                """))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        assertThat(venuePath).startsWith("/venues/");
        UUID venueId = UUID.fromString(venuePath.substring("/venues/".length()));

        mvc.perform(get(venuePath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isOk());
        mvc.perform(get(venuePath).header("Authorization", "Bearer owner-b"))
                .andExpect(status().isNotFound());


        String offeringBody = """
                {"venueId":"%s","type":"CLASS","name":"Pottery","durationMinutes":60,
                 "capacity":8,"maxPerOrder":2,"priceTiers":[{"name":"Standard","amount":1250.50,"currency":"LKR"}]}
                """.formatted(venueId);
        String offeringPath = mvc.perform(post("/offerings").header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON).content(offeringBody))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.priceTiers[0].price.amount").value(1250.50))
                .andExpect(jsonPath("$.priceTiers[0].price.currency").value("LKR"))
                .andExpect(jsonPath("$.waitlistEnabled").value(false))
                .andReturn().getResponse().getHeader("Location");
        assertThat(offeringPath).startsWith("/offerings/");
        mvc.perform(get(offeringPath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"));
        mvc.perform(get(offeringPath).header("Authorization", "Bearer owner-b"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/offerings").header("Authorization", "Bearer owner-b")
                        .contentType(MediaType.APPLICATION_JSON).content(offeringBody))
                .andExpect(status().isNotFound());

        mvc.perform(put(offeringPath).header("Authorization", "Bearer owner-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(offeringBody.replace("CLASS", "TIMED_ENTRY").replace("Pottery", "Timed Gallery Entry")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("TIMED_ENTRY"));
        mvc.perform(delete(offeringPath).header("Authorization", "Bearer owner-b"))
                .andExpect(status().isNotFound());
        mvc.perform(delete(offeringPath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isNoContent());
        mvc.perform(get(offeringPath).header("Authorization", "Bearer owner-a"))
                .andExpect(status().isNotFound());

        transactions.executeWithoutResult(transaction -> {
            jdbc.execute("SET LOCAL ROLE spotlock_booking_runtime");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM venue", Long.class)).isZero();
            jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, TENANT_B.toString());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM venue WHERE id = ?", Long.class, venueId)).isZero();
        });
    }

    private void createBusiness(String token, String slug) throws Exception {
        mvc.perform(post("/tenants").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"slug":"%s","name":"Test Business","country":"LK","currency":"LKR","timeZone":"Asia/Colombo"}
                                """.formatted(slug)))
                .andExpect(status().isCreated());
    }

    private static Jwt owner(String token, UUID tenantId) {
        return Jwt.withTokenValue(token).header("alg", "RS256").subject(token)
                .claim("azp", "spotlock-web")
                .claim("tenant_id", tenantId.toString())
                .claim("realm_access", Map.of("roles", List.of("OWNER")))
                .build();
    }
}
