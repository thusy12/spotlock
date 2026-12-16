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
    void refusesToIssueWithMissingKey() {
        assertThatThrownBy(() -> new TicketSigner("")).isInstanceOf(IllegalArgumentException.class);
    }
}
