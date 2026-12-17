package dev.spotlock.order.ticket;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketSignerTest {
    @Test
    void bindsTicketToTenantOrderAndSlotAndRejectsTampering() {
        var signer = new TicketSigner("test-only-ticket-signing-key-32-bytes");
        var tenant = UUID.randomUUID();
        var order = UUID.randomUUID();
        var slot = UUID.randomUUID();
        var ticket = UUID.randomUUID();
        String signed = signer.sign(tenant, order, slot, ticket);
        assertThat(signer.verify(signed, tenant, order, slot, ticket)).isTrue();
        assertThat(signer.verify(signed + "x", tenant, order, slot, ticket)).isFalse();
        assertThat(signer.verify(signed, UUID.randomUUID(), order, slot, ticket)).isFalse();
        assertThat(signer.verify(signed, tenant, order, UUID.randomUUID(), ticket)).isFalse();
        assertThat(signer.verify(signed, tenant, order, slot, UUID.randomUUID())).isFalse();
    }

    @Test
    void guestAccessIsOrderBoundAndExpiresAtTheDeadline() {
        var signer = new TicketSigner("test-only-ticket-signing-key-32-bytes");
        var tenant = UUID.randomUUID();
        var order = UUID.randomUUID();
        var now = java.time.Instant.ofEpochSecond(5000);
        var deadline = now.plusSeconds(60);
        var token = signer.guestToken(tenant, order, deadline);
        assertThat(signer.guestTenant(token, order, now)).contains(tenant);
        assertThat(signer.guestTenant(token, order, deadline)).isEmpty();
        assertThat(signer.guestTenant(token, UUID.randomUUID(), now)).isEmpty();
        assertThat(signer.guestTenant(token.replace(tenant.toString(), UUID.randomUUID().toString()), order, now))
                .isEmpty();
        assertThat(signer.guestTenant(null, order, now)).isEmpty();
        assertThat(signer.guestTenant("guest1.invalid.id.bad.signature", order, now)).isEmpty();
        assertThat(signer.guestTenant(signer.sign(tenant, order, UUID.randomUUID(), UUID.randomUUID()), order, now))
                .isEmpty();
    }

    @Test
    void refusesToIssueWithMissingKey() {
        assertThatThrownBy(() -> new TicketSigner("")).isInstanceOf(IllegalArgumentException.class);
    }
}
