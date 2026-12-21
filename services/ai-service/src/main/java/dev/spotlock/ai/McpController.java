package dev.spotlock.ai;

import java.time.DateTimeException;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
class McpController {
    private static final List<String> VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26");
    private final BookingReports reports;
    private final McpTools tools;
    private final JsonMapper json;

    McpController(BookingReports reports, McpTools tools, JsonMapper json) {
        this.reports = reports;
        this.tools = tools;
        this.json = json;
    }

    @PostMapping(path = "/mcp", consumes = "application/json", produces = "application/json")
    ResponseEntity<?> handle(HttpServletRequest request, @RequestBody JsonNode rpc) {
        if (request.getHeader("Origin") != null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        var key = request.getHeader("X-API-Key");
        if (key == null || !key.matches("slk_[0-9a-f]{64}") || java.util.Collections.list(request.getHeaders("X-API-Key")).size() != 1) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        var access = reports.access(key);
        var version = request.getHeader("MCP-Protocol-Version");
        if (version != null && !VERSIONS.contains(version)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        var method = rpc.path("method").asString("");
        var id = rpc.path("id");
        if (!"2.0".equals(rpc.path("jsonrpc").asString("")) || method.isEmpty()) {
            return error(null, -32600, "Invalid request");
        }
        if (id.isMissingNode() && method.startsWith("notifications/")) {
            return ResponseEntity.accepted().build();
        }
        if (!id.isString() && !id.isIntegralNumber()) {
            return error(null, -32600, "Invalid request ID");
        }
        var params = rpc.path("params");
        return switch (method) {
            case "initialize" -> success(id, initialize(params.path("protocolVersion").asString("")));
            case "ping" -> success(id, Map.of());
            case "tools/list" -> success(id, Map.of("tools", tools.list(access)));
            case "tools/call" -> call(id, params, key, access);
            default -> error(id, -32601, "Method not found");
        };
    }

    private Map<String, Object> initialize(String version) {
        return Map.of("protocolVersion", VERSIONS.contains(version) ? version : VERSIONS.getFirst(),
                "capabilities", Map.of("tools", Map.of("listChanged", false)),
                "serverInfo", Map.of("name", "spotlock", "version", "1.0.0"));
    }

    private ResponseEntity<?> call(JsonNode id, JsonNode params, String key, BookingReports.Access access) {
        try {
            var args = params.has("arguments") ? params.get("arguments") : json.createObjectNode();
            var output = tools.call(access, key, params.path("name").asString(""), args);
            return success(id, Map.of("content", List.of(Map.of("type", "text", "text", json.writeValueAsString(output)))));
        } catch (IllegalArgumentException | DateTimeException invalid) {
            return error(id, -32602, "Unknown tool or invalid arguments");
        } catch (ResponseStatusException failure) {
            if (failure.getStatusCode().value() == 401) {
                throw failure;
            }
            return success(id, Map.of("isError", true, "content",
                    List.of(Map.of("type", "text", "text", "Report unavailable. Check the session and date range."))));
        }
    }

    private static ResponseEntity<?> success(JsonNode id, Object result) {
        return ResponseEntity.ok(Map.of("jsonrpc", "2.0", "id", id, "result", result));
    }

    private ResponseEntity<?> error(JsonNode id, int code, String message) {
        var body = json.createObjectNode().put("jsonrpc", "2.0");
        body.set("id", id);
        body.putObject("error").put("code", code).put("message", message);
        return ResponseEntity.ok(body);
    }
}
