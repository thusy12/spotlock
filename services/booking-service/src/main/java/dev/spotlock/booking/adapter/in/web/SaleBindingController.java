package dev.spotlock.booking.adapter.in.web;

import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import dev.spotlock.booking.adapter.out.persistence.OfferingStore;

@RestController
class SaleBindingController {
    private static final String PATH = "/internal/offerings/{offering}/sales/{sale}";
    private final OfferingStore offerings;

    SaleBindingController(OfferingStore offerings) {
        this.offerings = offerings;
    }

    @GetMapping("/internal/sales/{sale}/sold")
    long sold(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID sale) {
        return offerings.soldForSale(UUID.fromString(jwt.getClaimAsString("tenant_id")), sale);
    }

    @PutMapping(PATH)
    void activate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID offering, @PathVariable UUID sale,
                  @RequestParam long opensAt) {
        offerings.configureSale(UUID.fromString(jwt.getClaimAsString("tenant_id")), offering, sale, opensAt, false);
    }

    @DeleteMapping(PATH)
    void deactivate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID offering, @PathVariable UUID sale) {
        offerings.configureSale(UUID.fromString(jwt.getClaimAsString("tenant_id")), offering, sale, 0, true);
    }
}
