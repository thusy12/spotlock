package dev.spotlock.booking;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import dev.spotlock.booking.config.BookingSecurity;
import dev.spotlock.booking.config.TenantContext;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BookingSecurityTest.VenueProbe.class)
@Import({BookingSecurity.class, BookingSecurityTest.VenueProbe.class})
class BookingSecurityTest {
    private static final String TENANT = "00000000-0000-4000-8000-000000000001";
    private static final String OTHER_TENANT = "00000000-0000-4000-8000-000000000002";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private JwtDecoder decoder;

    @Test
    void forbiddenRoleIsRejectedBeforeBodyValidation() throws Exception {
        when(decoder.decode("staff-token")).thenReturn(token("staff-token", "STAFF").claim("tenant_id", TENANT).build());

        mvc.perform(post("/venues").header("Authorization", "Bearer staff-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void ownerWithInvalidBodyGetsValidationError() throws Exception {
        when(decoder.decode("owner-token")).thenReturn(token("owner-token", "OWNER").claim("tenant_id", TENANT).build());

        mvc.perform(post("/venues").header("Authorization", "Bearer owner-token")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void businessIdComesFromTokenEvenWhenCallerSuppliesAnotherValue() throws Exception {
        when(decoder.decode("owner-token")).thenReturn(token("owner-token", "OWNER").claim("tenant_id", TENANT).build());

        mvc.perform(post("/venues").header("Authorization", "Bearer owner-token")
                        .header("X-Tenant-Id", OTHER_TENANT).param("tenant_id", OTHER_TENANT)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Studio","tenantId":"%s"}
                                """.formatted(OTHER_TENANT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(TENANT));
    }

    @Test
    void ownerWithoutBusinessIdCannotUseStaffEndpoint() throws Exception {
        when(decoder.decode("owner-token")).thenReturn(token("owner-token", "OWNER").build());

        mvc.perform(post("/venues").header("Authorization", "Bearer owner-token")
                        .header("X-Tenant-Id", TENANT).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void missingTokenReturnsUnauthorizedProblem() throws Exception {
        mvc.perform(post("/venues").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(401));
    }

    private static Jwt.Builder token(String value, String role) {
        return Jwt.withTokenValue(value)
                .header("alg", "RS256")
                .subject("demo-user")
                .claim("azp", "spotlock-web")
                .claim("realm_access", Map.of("roles", List.of(role)));
    }

    @TestComponent
    @RestController
    static class VenueProbe {
        @PostMapping("/venues")
        Map<String, String> create(@Valid @RequestBody VenueInput input, @AuthenticationPrincipal Jwt jwt) {
            return Map.of("tenantId", TenantContext.from(jwt).orElseThrow().tenantId().toString());
        }
    }

    record VenueInput(@NotBlank String name, String tenantId) {}
}
