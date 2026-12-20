package dev.spotlock.order.checkout;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.spotlock.order.domain.OrderStatus;
import dev.spotlock.order.payment.PaymentGateway;
import dev.spotlock.order.ticket.TicketSigner;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class CheckoutController {
    private final BookingHoldClient booking;
    private final OrderStore orders;
    private final PaymentGateway payments;
    private final TicketSigner signer;

    CheckoutController(BookingHoldClient booking, OrderStore orders, PaymentGateway payments, TicketSigner signer) {
        this.signer = signer;
        this.booking = booking;
        this.orders = orders;
        this.payments = payments;
    }

    @GetMapping("/public/orders/{id}")
    ResponseEntity<OrderStore.Receipt> receipt(@PathVariable UUID id,
            @RequestHeader(value = "X-Order-Token", required = false) String token) {
        var receipt = signer.guestTenant(token, id, Instant.now())
                .flatMap(tenant -> orders.receipt(tenant, id))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found."));
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .header("X-Order-Token", token).body(receipt);
    }

    @PostMapping("/public/orders")
    ResponseEntity<Order> create(@Valid @RequestBody Request request) {
        return checkout(request, null);
    }

    enum Method { CASH, CARD_PRESENT }
    record WalkIn(@NotNull @Valid Request booking, @NotNull Method method,
                  @NotNull BigDecimal expectedTotal, @NotBlank String currency) {}
    record Payment(UUID tenant, String actor, UUID key, Method method, BigDecimal total, String currency) {}

    @PostMapping("/orders/walk-in")
    ResponseEntity<Order> walkIn(@AuthenticationPrincipal Jwt jwt, @RequestHeader("Idempotency-Key") UUID key,
                                 @Valid @RequestBody WalkIn sale) {
        var tenant = BookingManagementController.tenant(jwt);
        if (jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return checkout(sale.booking(), new Payment(tenant, jwt.getSubject(), key, sale.method(),
                sale.expectedTotal(), sale.currency()));
    }

    @PostMapping("/public/orders/{id}/attendance")
    ResponseEntity<Void> attend(@PathVariable UUID id, @RequestHeader("X-Order-Token") String token,
                                @RequestHeader("Idempotency-Key") UUID key) {
        var tenant = signer.guestTenant(token, id, Instant.now())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!orders.attend(tenant, id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        return ResponseEntity.noContent().build();
    }

    private ResponseEntity<Order> checkout(Request request, Payment payment) {
        try {
            if (payment != null) {
                var previous = orders.previousWalkIn(request, payment);
                if (previous.isPresent()) {
                    return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                            .body(previous.get());
                }
            }
            var hold = booking.find(request.holdId());
            if (payment != null) {
                if (!payment.tenant().equals(hold.tenantId())) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                }
                var sale = createOrder(hold, request, payment);
                return ResponseEntity.status(HttpStatus.CREATED)
                        .cacheControl(org.springframework.http.CacheControl.noStore()).body(sale);
            }
            var order = orders.find(hold.tenantId(), request).orElseGet(() -> createOrder(hold, request, null));
            if (order.status() == OrderStatus.PENDING_PAYMENT) {
                if (order.total().signum() == 0) {
                    var confirmed = order.status().transitionTo(OrderStatus.CONFIRMED);
                    orders.confirmFree(hold.tenantId(), order.id());
                    order = order.withPayment(confirmed, null);
                } else {
                    var intent = payments.createIntent(order.id(), order.total(), order.currency());
                    orders.attachPaymentIntent(hold.tenantId(), order.id(), intent.id());
                    order = order.withPayment(order.status(), intent.clientSecret());
                }
            }
            return ResponseEntity.created(URI.create("/public/orders/" + order.id()))
                    .header("X-Order-Token", signer.guestToken(hold.tenantId(), order.id(),
                            Instant.now().plus(java.time.Duration.ofHours(24))))
                    .cacheControl(org.springframework.http.CacheControl.noStore()).body(order);
        } catch (PaymentGateway.InvalidAmount exception) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Order amount cannot be charged in this currency.");
        } catch (PaymentGateway.Unavailable exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payment initiation is temporarily unavailable.");
        } catch (CheckoutException exception) {
            throw switch (exception.reason()) {
                case HOLD_UNAVAILABLE -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Active hold not found.");
                case BOOKING_UNAVAILABLE -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Hold validation is temporarily unavailable.");
                case INVALID_TIERS -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select valid price tiers in one currency matching the held quantity.");
                case CUSTOMER_LIMIT -> new ResponseStatusException(HttpStatus.CONFLICT,
                        "The customer booking limit for this slot would be exceeded.");
                case ORDER_EXISTS -> new ResponseStatusException(HttpStatus.CONFLICT, "An order already exists for this hold.");
                case PAYMENT_CONFLICT -> new ResponseStatusException(HttpStatus.CONFLICT, "The order is no longer eligible for this payment.");
            };
        }
    }

    private Order createOrder(BookingHoldClient.Hold hold, Request request, Payment payment) {
        var lines = snapshot(hold, request.tiers());
        BigDecimal subtotal = lines.stream().map(Line::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal fees = BigDecimal.ZERO.setScale(2);
        if (payment != null && (payment.total().compareTo(subtotal) != 0
                || !payment.currency().equals(lines.getFirst().currency()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Price changed. Check the amount collected.");
        }
        var status = payment != null || subtotal.signum() == 0 ? OrderStatus.PENDING_PAYMENT.transitionTo(OrderStatus.CONFIRMED)
                : OrderStatus.PENDING_PAYMENT;
        var order = new Order(UUID.randomUUID(), request.holdId(), status, hold.quantity(), hold.expiresAt(),
                lines.getFirst().currency(), lines, subtotal, fees, subtotal.add(fees), null);
        return payment == null ? orders.insertOrResume(hold, request, order)
                : orders.saveWalkIn(hold, request, order, payment);
    }

    static List<TierRequest> normalizedSelections(List<TierRequest> selections) {
        return selections.stream().map(tier -> new TierRequest(tier.name().trim(), tier.quantity()))
                .sorted(Comparator.comparing(TierRequest::name)).toList();
    }

    static List<Line> snapshot(BookingHoldClient.Hold hold, List<TierRequest> selections) {
        if (hold.maxPerOrder() <= 0) {
            throw new CheckoutException(CheckoutException.Reason.BOOKING_UNAVAILABLE);
        }
        if (hold.quantity() > hold.maxPerOrder()) {
            throw new CheckoutException(CheckoutException.Reason.CUSTOMER_LIMIT);
        }
        if (selections.stream().mapToLong(TierRequest::quantity).sum() != hold.quantity()) {
            throw new CheckoutException(CheckoutException.Reason.INVALID_TIERS);
        }
        var lines = new ArrayList<Line>();
        var selectedNames = new HashSet<String>();
        for (var selection : selections) {
            String name = selection.name().trim();
            var matching = hold.priceTiers().stream().filter(tier -> tier.name().equals(name)).toList();
            if (!selectedNames.add(name) || matching.size() != 1) {
                throw new CheckoutException(CheckoutException.Reason.INVALID_TIERS);
            }
            var price = matching.getFirst().price();
            if (!lines.isEmpty() && !lines.getFirst().currency().equals(price.currency())) {
                throw new CheckoutException(CheckoutException.Reason.INVALID_TIERS);
            }
            lines.add(new Line(name, selection.quantity(), price.amount(), price.currency(),
                    price.amount().multiply(BigDecimal.valueOf(selection.quantity()))));
        }
        return List.copyOf(lines);
    }

    record Request(@NotNull UUID holdId, @NotNull @Valid Customer customer,
                   @NotEmpty @Size(max = 100) List<@NotNull @Valid TierRequest> tiers) {}
    record Customer(@NotBlank @Size(max = 200) String name,
                    @NotBlank @Email @Size(max = 254) String email, @Size(max = 50) String phone) {}
    record TierRequest(@NotBlank String name, @Positive int quantity) {}
    record Line(String name, int quantity, BigDecimal unitPrice, String currency, BigDecimal total) {}
    record Order(UUID id, UUID holdId, OrderStatus status, int quantity, Instant holdExpiresAt,
                 String currency, List<Line> tiers, BigDecimal subtotal, BigDecimal fees, BigDecimal total,
                 @JsonInclude(JsonInclude.Include.NON_NULL) String clientSecret) {
        Order withPayment(OrderStatus status, String clientSecret) {
            return new Order(id, holdId, status, quantity, holdExpiresAt, currency, tiers, subtotal, fees, total,
                    clientSecret);
        }
    }
}
