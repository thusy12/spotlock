package dev.spotlock.ai;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class McpTest {
    private final BookingReports reports = mock(BookingReports.class);
    private final PredictionService predictions = mock(PredictionService.class);
    private final McpTools tools = new McpTools(reports, predictions);
    private final JsonMapper json = JsonMapper.builder().build();
    private final String key = "slk_" + "a".repeat(64);
    private final UUID tenant = UUID.randomUUID();
    private final UUID slot = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.standaloneSetup(new McpController(reports, tools, json)).build();
        when(reports.access(key)).thenReturn(new BookingReports.Access(tenant, Set.of("sessions:read")));
    }

    private String rpc(String method, String params) throws Exception {
        var request = json.createObjectNode().put("jsonrpc", "2.0").put("method", method).put("id", 1);
        request.set("params", json.readTree(params));
        return mvc.perform(post("/mcp").header("X-API-Key", key).contentType("application/json")
                .content(request.toString())).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void acceptsHandshakeAndFiltersBothDiscoveryAndExecution() throws Exception {
        assertThat(rpc("initialize", "{}")).contains("protocolVersion", "spotlock");
        mvc.perform(post("/mcp").header("X-API-Key", key).contentType("application/json").content("""
                {"jsonrpc":"2.0","method":"notifications/initialized"}
                """)).andExpect(status().isAccepted());
        assertThat(rpc("tools/list", "{}")).contains("occupancy", "readOnlyHint")
                .doesNotContain("waitlist", "no_show_risks");
        for (var tool : List.of("waitlist", "no_show_risks", "cancel")) {
            assertThat(rpc("tools/call", """
                    {"name":"%s","arguments":{}}
                    """.formatted(tool))).contains("-32602");
        }
        verifyNoInteractions(predictions);
    }

    @Test
    void thisWeekUsesWeightedSoldCapacityWithoutHoldsOrCancelledSessions() throws Exception {
        var day = LocalDate.of(2027, 1, 4);
        when(reports.sessions(key, null, null)).thenReturn(new BookingReports.Report("Asia/Colombo",
                day, day.plusDays(7), List.of(
                new BookingReports.Slot(slot, "A", "", "", 10, 9, 1, "OPEN"),
                new BookingReports.Slot(UUID.randomUUID(), "B", "", "", 30, 1, 0, "OPEN"),
                new BookingReports.Slot(UUID.randomUUID(), "C", "", "", 20, 0, 0, "CANCELLED"))));
        var reply = json.readTree(rpc("tools/call", """
                {"name":"occupancy"}
                """));
        var result = json.readTree(reply.at("/result/content/0/text").asString());
        assertThat(result.get("occupancyPercent").asDouble()).isEqualTo(25.0);
        assertThat(result.get("capacity").asInt()).isEqualTo(40);
        assertThat(rpc("tools/call", """
                {"name":"occupancy","arguments":{"tenantId":"other"}}
                """)).contains("-32602");
    }

    @Test
    void checksEveryRequestAndRejectsBrowserOrigins() throws Exception {
        mvc.perform(post("/mcp").contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post("/mcp").contentType("application/json").header("Origin", "https://example.org")
                .header("X-API-Key", key).content("{}")).andExpect(status().isForbidden());
        when(reports.access(key)).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        mvc.perform(post("/mcp").contentType("application/json").header("X-API-Key", key).content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
