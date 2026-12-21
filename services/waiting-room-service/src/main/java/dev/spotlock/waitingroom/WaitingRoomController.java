package dev.spotlock.waitingroom;

import java.net.URI;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class WaitingRoomController {
    private static final String SALE = "/sales/{saleId}";
    private static final String QUEUE = "/public/sales/{saleId}/queue";
    private static final String KEY = "Idempotency-Key";
    private final SaleStore sales;
    private final SaleQueue queue;
    private final OfferingLookup offerings;

    private final AdmissionPass passes;

    WaitingRoomController(SaleStore sales, SaleQueue queue, OfferingLookup offerings, AdmissionPass passes) {
        this.passes = passes;
        this.sales = sales;
        this.queue = queue;
        this.offerings = offerings;
    }

    @PostMapping("/sales")
    ResponseEntity<Sale> create(@AuthenticationPrincipal Jwt jwt, @RequestHeader(KEY) String key,
                                @Valid @RequestBody Sale.Settings settings) {
        validateKey(key);
        passes.requireConfigured();
        offerings.requireOwned(settings.offeringId(), jwt.getTokenValue());
        Sale sale = sales.create(tenant(jwt), settings, key);
        offerings.bind(sale, jwt.getTokenValue(), false);
        return ResponseEntity.created(URI.create("/sales/" + sale.id())).body(sale);
    }

    record Stats(long waiting, long admitted, long sold, long blocked) {}

    @GetMapping(SALE + "/stats")
    ResponseEntity<Stats> stats(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID saleId) {
        var counts = queue.counts(tenant(jwt), saleId);
        long sold = offerings.sold(saleId, jwt.getTokenValue());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Stats(counts.waiting(), counts.admitted(), sold, counts.blocked()));
    }

    @GetMapping(SALE)
    Sale find(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID saleId) {
        return sales.find(tenant(jwt), saleId);
    }

    @PutMapping(SALE)
    Sale update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID saleId, @Valid @RequestBody Limits limits) {
        UUID tenant = tenant(jwt);
        sales.update(tenant, saleId, limits.admissionRatePerMinute(), limits.maxPerPerson());
        return sales.find(tenant, saleId);
    }

    @DeleteMapping(SALE)
    ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID saleId) {
        offerings.bind(sales.find(tenant(jwt), saleId), jwt.getTokenValue(), true);
        sales.delete(tenant(jwt), saleId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(QUEUE)
    ResponseEntity<SaleQueue.Position> join(@PathVariable UUID saleId, @RequestHeader(KEY) String key) {
        validateKey(key);
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(queue.join(saleId, key));
    }

    @GetMapping(QUEUE + "/{visitorId}")
    ResponseEntity<SaleQueue.Position> lookup(@PathVariable UUID saleId, @PathVariable UUID visitorId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(queue.lookup(saleId, visitorId));
    }

    @ExceptionHandler(DataAccessException.class)
    ProblemDetail unavailable() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "The waiting room is unavailable.");
    }

    private static UUID tenant(Jwt jwt) {
        return UUID.fromString(jwt.getClaimAsString("tenant_id"));
    }

    private static void validateKey(String key) {
        if (key.isBlank() || key.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use an idempotency key of 1 to 128 characters.");
        }
    }

    record Limits(@Positive int admissionRatePerMinute, @Positive int maxPerPerson) {}
}
