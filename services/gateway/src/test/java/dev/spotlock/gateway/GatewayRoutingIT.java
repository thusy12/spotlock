package dev.spotlock.gateway;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.kafka.listener.auto-startup=false",
        "SPOTLOCK_TRUST_PROXY=true",
        "SPOTLOCK_RATE_PER_SECOND=1",
        "SPOTLOCK_RATE_BURST=30",
        "SPOTLOCK_RATE_REQUESTED_TOKENS=30"
})
@Testcontainers
class GatewayRoutingIT {
    private static final String SECRET = java.util.UUID.randomUUID().toString();
    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
    private static final HttpServer BOOKING = booking();

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry properties) {
        properties.add("SPOTLOCK_ADMISSION_SECRET", () -> SECRET);
        properties.add("spring.data.redis.host", REDIS::getHost);
        properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        properties.add("SPOTLOCK_BOOKING_URL", () -> "http://127.0.0.1:" + BOOKING.getAddress().getPort());
        properties.add("SPOTLOCK_WAITING_ROOM_URL", () -> "http://127.0.0.1:" + BOOKING.getAddress().getPort());
        properties.add("SPOTLOCK_ORDER_URL", () -> "http://127.0.0.1:" + BOOKING.getAddress().getPort());
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.data.redis.core.ReactiveStringRedisTemplate redis;

    @LocalServerPort private int port;
    @MockitoBean private ReactiveJwtDecoder decoder;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @AfterAll
    static void stopBookingStub() {
        BOOKING.stop(0);
    }

    @Test
    void routesRequestsAndEnforcesAuthenticationCorsAndRedisRateLimits() throws Exception {
        var preflight = send(request("/venues").method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "http://localhost:5173").header("Access-Control-Request-Method", "POST"));
        assertThat(preflight.statusCode()).isEqualTo(200);
        assertThat(preflight.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:5173");

        assertThat(send(request("/sales")).statusCode()).isEqualTo(401);
        assertThat(send(request("/public/sales/show/queue").POST(HttpRequest.BodyPublishers.noBody())).body())
                .startsWith("/public/sales/show/queue|");
        assertThat(send(request("/venues")).statusCode()).isEqualTo(401);
        when(decoder.decode("demo-token")).thenReturn(Mono.just(Jwt.withTokenValue("demo-token")
                .header("alg", "RS256").subject("demo-owner").build()));
        assertThat(send(request("/venues").header("Authorization", "Bearer demo-token")).body()).startsWith("/venues|");

        assertThat(send(request("/api-keys").header("X-API-Key", "test-key")).statusCode()).isEqualTo(401);
        assertThat(send(request("/api/slots").header("X-API-Key", "test-key")).statusCode()).isEqualTo(200);
        assertThat(send(request("/api/slots/example/waitlist")).statusCode()).isEqualTo(429);
        var response = send(request("/public/demo/offerings").header("X-Correlation-Id", "demo-trace"));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("/public/demo/offerings|demo-trace");
        assertThat(response.headers().firstValue("X-Correlation-Id")).contains("demo-trace");
        assertThat(send(request("/public/demo/offerings")).statusCode()).isEqualTo(429);
        assertThat(send(request("/booking/v3/api-docs")).body()).startsWith("/v3/api-docs|");
        assertThat(send(request("/public/orders").POST(HttpRequest.BodyPublishers.ofString("{}"))).body())
                .startsWith("/public/orders|");
        assertThat(send(request("/public/orders/example").header("X-Order-Token", "guest")).body())
                .startsWith("/public/orders/example|");
        assertThat(send(request("/internal/holds/" + java.util.UUID.randomUUID())).statusCode()).isEqualTo(401);
    }

    @Test
    void checksSalePassesBeforeForwarding() throws Exception {
        var sale = java.util.UUID.randomUUID();
        String path = "/public/demo/sales/" + sale + "/holds";
        String header = "X-Admission-Token";
        var body = HttpRequest.BodyPublishers.ofString("{}");
        assertThat(send(request(path).POST(body)).statusCode()).isEqualTo(403);
        assertThat(send(request(path).header(header, "invalid").POST(body)).statusCode()).isEqualTo(403);
        assertThat(send(request(path).header(header, token(sale, -1)).POST(body)).statusCode()).isEqualTo(403);
        assertThat(send(request(path).header(header, token(java.util.UUID.randomUUID(), 60)).POST(body)).statusCode())
                .isEqualTo(403);
        when(decoder.decode("admitted")).thenReturn(Mono.just(Jwt.withTokenValue("admitted")
                .header("alg", "RS256").subject("admitted").build()));
        assertThat(send(request(path).header("Authorization", "Bearer admitted").header(header, token(sale, 60)).POST(body)).body()).startsWith(path + "|");
    }

    @Test
    void changingIpOrAccountCannotSkipTheOtherBudget() throws Exception {
        var sale = java.util.UUID.randomUUID();
        String hash = "spotlock:sale:{" + sale + "}";
        String path = "/public/sales/" + sale + "/queue";
        var fields = redis.<String, String>opsForHash();
        fields.put(hash, "tenant", "test").block();
        try {
            for (var user : java.util.List.of("first", "second")) {
                when(decoder.decode(user)).thenReturn(Mono.just(Jwt.withTokenValue(user)
                        .header("alg", "RS256").subject(user + sale).build()));
            }
            assertThat(join(path, "first", "192.0.2.8")).isEqualTo(200);
            assertThat(join(path, "second", "192.0.2.8")).isEqualTo(429);
            assertThat(join(path, "first", "192.0.2.9")).isEqualTo(429);
            assertThat(fields.get(hash, "blocked").block()).isEqualTo("2");
        } finally {
            redis.delete(hash).block();
        }
    }

    private int join(String path, String user, String address) throws Exception {
        return send(request(path).header("Authorization", "Bearer " + user)
                .header("X-Forwarded-For", address).POST(HttpRequest.BodyPublishers.noBody())).statusCode();
    }

    private String token(java.util.UUID sale, int seconds) throws Exception {
        var claims = new com.nimbusds.jwt.JWTClaimsSet.Builder().issuer("https://waiting-room.spotlock.invalid")
                .subject(java.util.UUID.randomUUID().toString()).audience("spotlock-holds").claim("sale", sale.toString())
                .expirationTime(java.util.Date.from(java.time.Instant.now().plusSeconds(seconds))).build();
        var jwt = new com.nimbusds.jwt.SignedJWT(new com.nimbusds.jose.JWSHeader(com.nimbusds.jose.JWSAlgorithm.HS256), claims);
        jwt.sign(new com.nimbusds.jose.crypto.MACSigner(SECRET));
        return jwt.serialize();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpServer booking() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                try (exchange) {
                    if (exchange.getRequestURI().getPath().equals("/api/slots")
                            && !"test-key".equals(exchange.getRequestHeaders().getFirst("X-API-Key"))) {
                        exchange.sendResponseHeaders(401, -1);
                        return;
                    }
                    var trace = exchange.getRequestHeaders().getFirst("X-Correlation-Id");
                    var body = (exchange.getRequestURI().getPath() + "|" + trace).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
