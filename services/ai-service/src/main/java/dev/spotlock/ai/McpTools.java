package dev.spotlock.ai;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class McpTools {
    private static final String READ = "sessions:read";
    private static final List<String> RANGE = List.of("from", "to");
    private static final List<String> DATE = List.of("date");
    private static final List<String> SLOT = List.of("slotId");
    private static final List<Tool> TOOLS = List.of(
            new Tool("occupancy", "Sold spots as a percentage of capacity. Omit both dates for this week.",
                    RANGE, Set.of(READ)),
            new Tool("list_sessions", "Sessions on one local date.", DATE, Set.of(READ)),
            new Tool("session_details", "Capacity, sold and held spots for one session.", SLOT, Set.of(READ)),
            new Tool("waitlist", "Waiting groups and requested spots for one session.", SLOT, Set.of("waitlist:read")),
            new Tool("no_show_risks", "Average recorded risk per session and model source for active unscanned orders.",
                    DATE, Set.of(READ, "risks:read")),
            new Tool("sales_summary", "Net spots sold by session for a date range, excluding cancelled sessions. No revenue.",
                    RANGE, Set.of(READ)));

    private record Tool(String name, String description, List<String> args, Set<String> scopes) {
        Map<String, Object> schema() {
            var fields = new LinkedHashMap<String, Object>();
            for (var arg : args) {
                fields.put(arg, Map.of("type", "string", "format", arg.equals("slotId") ? "uuid" : "date"));
            }
            var hint = args.equals(RANGE) ? " Supply both dates or neither. Local start inclusive, end exclusive, up to 31 days." : "";
            return Map.of("name", name, "description", description + hint,
                    "inputSchema", Map.of("type", "object", "properties", fields,
                            "required", args.equals(RANGE) ? List.of() : args, "additionalProperties", false),
                    "annotations", Map.of("readOnlyHint", true, "destructiveHint", false, "openWorldHint", false));
        }
    }

    private final BookingReports reports;
    private final PredictionService predictions;

    McpTools(BookingReports reports, PredictionService predictions) {
        this.reports = reports;
        this.predictions = predictions;
    }

    private List<Tool> available(BookingReports.Access access) {
        return TOOLS.stream().filter(tool -> access.scopes().containsAll(tool.scopes())).toList();
    }

    List<Map<String, Object>> list(BookingReports.Access access) {
        return available(access).stream().map(Tool::schema).toList();
    }

    Object call(BookingReports.Access access, String key, String name, JsonNode args) {
        var tool = available(access).stream().filter(t -> t.name().equals(name)).findFirst()
                .orElseThrow(IllegalArgumentException::new);
        if (!args.isObject() || !tool.args().containsAll(args.propertyNames())) {
            throw new IllegalArgumentException();
        }
        if (tool.args().equals(SLOT)) {
            var id = UUID.fromString(args.path("slotId").asString(""));
            return name.equals("waitlist") ? reports.waitlist(key, id) : reports.details(key, id);
        }
        if (tool.args().equals(DATE)) {
            var date = LocalDate.parse(args.path("date").asString(""));
            var report = reports.sessions(key, date, date.plusDays(1));
            if (name.equals("list_sessions")) {
                return report;
            }
            return predictions.sessionRisks(access.tenantId(), report.slots().stream().map(BookingReports.Slot::id).toList());
        }
        var from = args.isEmpty() ? null : LocalDate.parse(args.path("from").asString(""));
        var to = args.isEmpty() ? null : LocalDate.parse(args.path("to").asString(""));
        return totals(reports.sessions(key, from, to), name);
    }

    private static Map<String, Object> totals(BookingReports.Report report, String name) {
        var slots = report.slots().stream().filter(slot -> !"CANCELLED".equals(slot.status())).toList();
        long capacity = slots.stream().mapToLong(BookingReports.Slot::capacity).sum();
        long sold = slots.stream().mapToLong(BookingReports.Slot::sold).sum();
        var result = new LinkedHashMap<String, Object>();
        result.put("from", report.from());
        result.put("toExclusive", report.to());
        result.put("timeZone", report.timeZone());
        result.put("sold", sold);
        if (name.equals("occupancy")) {
            result.put("capacity", capacity);
            result.put("occupancyPercent", capacity == 0 ? null : Math.round(10000.0 * sold / capacity) / 100.0);
        } else {
            result.put("sessions", slots.stream().map(s -> Map.of("slotId", s.id(), "sold", s.sold())).toList());
        }
        return result;
    }
}
