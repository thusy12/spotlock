package dev.spotlock.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

import dev.spotlock.ai.application.port.out.AssistantPort;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AssistantController {
    private final JdbcTemplate jdbc;
    private final ObjectProvider<AssistantPort> provider;
    private final String business;
    private final String model;

    AssistantController(JdbcTemplate jdbc, ObjectProvider<AssistantPort> provider,
            @Value("${SPOTLOCK_ASSISTANT_TENANT:}") String business,
            @Value("${SPOTLOCK_ASSISTANT_MODEL:}") String model) {
        this.jdbc = jdbc;
        this.provider = provider;
        this.business = business;
        this.model = model;
    }

    record Message(String prompt) {}
    record Reply(String draft) {}

    @PostMapping("/assistant/messages")
    @Transactional
    public Reply draft(@AuthenticationPrincipal Jwt jwt, @RequestBody(required = false) Message message,
            @RequestHeader(value = "Idempotency-Key", required = false) UUID request) {
        var tenant = PredictionSecurity.tenant(jwt);
        if (!tenant.toString().equalsIgnoreCase(business) || model.isBlank() || provider.getIfAvailable() == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        if (request == null || message == null || message.prompt() == null || message.prompt().isBlank()
                || message.prompt().length() > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        jdbc.execute("SET LOCAL ROLE spotlock_ai_runtime");
        jdbc.queryForObject("SELECT set_config('spotlock.tenant_id', ?, true)", String.class, tenant.toString());
        // Serialize retries before making a billable call.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> { }, tenant + "/" + request);
        var hash = digest(message.prompt());
        var prior = jdbc.query("""
                SELECT actor, input_hash, draft FROM assistant_audit WHERE tenant_id = ? AND request_key = ?
                """, (row, i) -> {
            if (!jwt.getSubject().equals(row.getString(1)) || !hash.equals(row.getString(2))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT);
            }
            return new Reply(row.getString(3));
        }, tenant, request);
        if (!prior.isEmpty()) {
            return prior.getFirst();
        }
        var draft = provider.getObject().draft(model, message.prompt());
        jdbc.update("""
                INSERT INTO assistant_audit (tenant_id, request_key, actor, model, input_hash, draft)
                VALUES (?, ?, ?, ?, ?, ?)
                """, tenant, request, jwt.getSubject(), model, hash, draft);
        return new Reply(draft);
    }

    private static String digest(String prompt) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(prompt.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
