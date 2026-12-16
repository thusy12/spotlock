package dev.spotlock.order.payment;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StripePaymentGatewayTest {
    @Test
    void createsCardIntentUsingMinorUnitsAndOrderIdempotencyKey() throws IOException {
        var order = UUID.randomUUID();
        var received = new AtomicReference<Request>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/v1/payment_intents", exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    received.set(new Request(exchange.getRequestMethod(), headers.getFirst("Authorization"),
                            headers.getFirst("Idempotency-Key"),
                            new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                    byte[] response = """
                            {"id":"pi_test","client_secret":"pi_test_secret","livemode":false}
                            """.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            var gateway = new StripePaymentGateway("sk_test_example",
                    "http://127.0.0.1:" + server.getAddress().getPort());

            assertThat(gateway.createIntent(order, new BigDecimal("25.50"), "LKR"))
                    .isEqualTo(new PaymentGateway.Intent("pi_test", "pi_test_secret"));
            assertThat(received.get()).satisfies(request -> {
                assertThat(request.method()).isEqualTo("POST");
                assertThat(request.authorization()).isEqualTo("Bearer sk_test_example");
                assertThat(request.key()).isEqualTo(order.toString());
                assertThat(request.body()).contains("amount=2550", "currency=lkr", "payment_method_types%5B%5D=card",
                        "metadata%5Border_id%5D=" + order);
            });
            gateway.createIntent(order, new BigDecimal("500.00"), "JPY");
            assertThat(received.get().body()).contains("amount=500&", "currency=jpy");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsLiveKeysAndAmountsThatWouldNeedRounding() {
        var order = UUID.randomUUID();
        assertThatThrownBy(() -> new StripePaymentGateway("sk_live_example", "http://127.0.0.1")
                .createIntent(order, BigDecimal.ONE, "LKR")).isInstanceOf(PaymentGateway.Unavailable.class);
        assertThatThrownBy(() -> new StripePaymentGateway("sk_test_example", "http://127.0.0.1")
                .createIntent(order, new BigDecimal("500.25"), "JPY")).isInstanceOf(PaymentGateway.InvalidAmount.class);
    }

    @Test
    void postsOneRefundThenChecksPendingRefundById() throws IOException {
        UUID order = UUID.randomUUID();
        var received = new AtomicReference<Request>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            server.createContext("/v1/refunds", exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    received.set(new Request(exchange.getRequestMethod(), headers.getFirst("Authorization"),
                            headers.getFirst("Idempotency-Key"),
                            new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                    String status = exchange.getRequestURI().getPath().equals("/v1/refunds/re_test")
                            ? "succeeded" : "pending";
                    byte[] response = """
                            {"id":"re_test","payment_intent":"pi_test","amount":2500,"currency":"lkr","status":"%s"}
                            """.formatted(status).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            var url = "http://127.0.0.1:" + server.getAddress().getPort();
            var gateway = new StripePaymentGateway("sk_test_example", url);
            assertThatThrownBy(() -> new StripePaymentGateway("sk_live_example", url)
                    .refund(order, "pi_test", 2500, "LKR", null)).isInstanceOf(PaymentGateway.Unavailable.class);
            assertThat(received.get()).isNull();
            assertThat(gateway.refund(order, "pi_test", 2500, "LKR", null))
                    .isEqualTo(new PaymentGateway.Refund("re_test", false));
            assertThat(received.get().key()).isEqualTo("late-refund-" + order);
            assertThat(received.get().method()).isEqualTo("POST");
            assertThat(received.get().body()).contains("payment_intent=pi_test", "amount=2500");
            assertThat(gateway.refund(order, "pi_test", 2500, "LKR", "re_test"))
                    .isEqualTo(new PaymentGateway.Refund("re_test", true));
            assertThat(received.get().method()).isEqualTo("GET");
            assertThatThrownBy(() -> gateway.refund(order, "pi_other", 2500, "LKR", "re_test"))
                    .isInstanceOf(PaymentGateway.Unavailable.class);
        } finally {
            server.stop(0);
        }
    }

    private record Request(String method, String authorization, String key, String body) {}
}
