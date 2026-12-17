package dev.spotlock.notification;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ConfirmationListenerTest {
    private final UUID tenant = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final OrderClient orders = mock(OrderClient.class);
    private final EmailSender sender = mock(EmailSender.class);
    private final ConfirmationListener listener = new ConfirmationListener(new JsonMapper(), orders, sender, "https://example.org");
    private final Instant start = Instant.parse("2027-01-02T05:30:00Z");
    private final OrderClient.Delivery delivery = new OrderClient.Delivery("a@example.org", start,
            start.plusSeconds(1800), "signed");
    private final String event = """
            {"type":"order.confirmed","version":1,"tenantId":"%s","payload":{"orderId":"%s"}}
            """.formatted(tenant, order);

    @Test
    void sendsOnceAndSkipsCompletedReplay() {
        when(orders.pending(tenant, order)).thenReturn(delivery, null);
        listener.receive(event);
        listener.receive(event);
        verify(sender).send(eq(delivery.email()), eq("https://example.org/tickets/" + order + "#ticket=signed"),
                contains("DTSTART:20270102T053000Z\r\nDTEND:20270102T060000Z"));
        verify(orders).delivered(tenant, order);
    }

    @Test
    void resendUsesStoredRecipient() {
        when(orders.pending(tenant, order)).thenReturn(delivery);
        listener.receive(event.replace("order.confirmed", "order.confirmation.resend"));
        verify(sender).send(eq(delivery.email()), contains(order.toString()), contains("BEGIN:VCALENDAR"));
        verify(orders).delivered(tenant, order);
    }

    @Test
    void leavesFailedSendPending() {
        when(orders.pending(tenant, order)).thenReturn(delivery);
        doThrow(new IllegalStateException("offline")).when(sender).send(any(), any(), any());
        assertThatThrownBy(() -> listener.receive(event)).isInstanceOf(IllegalStateException.class);
        verify(orders, never()).delivered(tenant, order);
    }

    @Test
    void ignoresFailedAndUnsupportedEvents() {
        listener.receive(event.replace("confirmed", "failed"));
        listener.receive(event.replace("version\":1", "version\":2"));
        verifyNoInteractions(orders, sender);
    }

    @Test
    void calendarUsesStableUidWithoutPrivateLink() {
        assertThat(ConfirmationListener.calendar(order, delivery, start))
                .contains("UID:" + order + "@spotlock.test\r\n")
                .endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n")
                .doesNotContain(delivery.token(), delivery.email());
    }
}
