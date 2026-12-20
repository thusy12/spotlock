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
    private final UUID slot = UUID.randomUUID();
    private final BookingClient bookings = mock(BookingClient.class);
    private final EmailSender sender = mock(EmailSender.class);
    private final ConfirmationListener listener = new ConfirmationListener(new JsonMapper(), orders, bookings, sender, "https://example.org");
    private final Instant start = Instant.parse("2027-01-02T05:30:00Z");
    private final OrderClient.Delivery delivery = new OrderClient.Delivery("a@example.org", start,
            start.plusSeconds(1800), "signed");
    private final String event = """
            {"type":"order.confirmed","version":1,"tenantId":"%s","payload":{"orderId":"%s","slotId":"%s"}}
            """.formatted(tenant, order, slot);

    @org.junit.jupiter.api.BeforeEach
    void branding() {
        when(bookings.session(tenant, slot)).thenReturn(new BookingClient.Session(
                "Demo & Studio", "#224466", "https://example.org/logo.png", "Yoga", start, "Asia/Colombo"));
    }

    @Test
    void sendsOnceAndSkipsCompletedReplay() {
        when(orders.pending(tenant, order)).thenReturn(delivery, null);
        listener.receive(event);
        listener.receive(event);
        verify(sender).send(eq(delivery.email()), argThat(mail ->
                mail.plain().contains("https://example.org/tickets/" + order + "#ticket=signed")
                && mail.html().contains("Demo &amp; Studio")
                && mail.calendar().contains("DTSTART:20270102T053000Z\r\nDTEND:20270102T060000Z")));
        verify(orders).delivered(tenant, order);
    }

    @Test
    void reminderUsesPrivateTicketLinkAndAcknowledgesDelivery() {
        var kind = OrderClient.Kind.REMINDER;
        when(orders.pending(tenant, order, kind)).thenReturn(
                new OrderClient.Notice(delivery.email(), java.math.BigDecimal.ZERO, "USD", false, "signed"), null);
        listener.receive(event.replace("order.confirmed", "order.reminder"));
        listener.receive(event.replace("order.confirmed", "order.reminder"));
        verify(sender).send(eq(delivery.email()), argThat(mail -> mail.html().contains("Confirm or release")
                && mail.plain().contains("/tickets/" + order + "#ticket=signed")));
        verify(orders).delivered(tenant, order, kind);
    }

    @Test
    void resendUsesStoredRecipient() {
        when(orders.pending(tenant, order)).thenReturn(delivery);
        listener.receive(event.replace("order.confirmed", "order.confirmation.resend"));
        verify(sender).send(eq(delivery.email()), argThat(mail ->
                mail.plain().contains(order.toString()) && mail.calendar().contains("BEGIN:VCALENDAR")));
        verify(orders).delivered(tenant, order);
    }

    @Test
    void leavesFailedSendPending() {
        when(orders.pending(tenant, order)).thenReturn(delivery);
        doThrow(new IllegalStateException("offline")).when(sender).send(any(), any());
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
    void cancellationAndRefundHaveIndependentDeliveryReceipts() {
        var notice = new OrderClient.Notice("guest@example.org", new java.math.BigDecimal("4500"), "LKR");
        when(orders.pending(tenant, order, OrderClient.Kind.CANCELLATION)).thenReturn(notice, null);
        when(orders.pending(tenant, order, OrderClient.Kind.REFUND)).thenReturn(notice, null);
        for (String type : new String[]{"cancelled", "refunded"}) {
            listener.receive(event.replace("confirmed", type));
            listener.receive(event.replace("confirmed", type));
        }
        var messages = org.mockito.ArgumentCaptor.forClass(EmailSender.Message.class);
        verify(sender, times(2)).send(eq(notice.email()), messages.capture());
        var cancellation = messages.getAllValues().getFirst();
        assertThat(cancellation.plain()).contains("Booking cancelled", "LKR 4,500.00", "separate email");
        assertThat(messages.getValue().plain()).contains("Refund processed", "LKR 4,500.00", order.toString());
        for (var mail : messages.getAllValues()) {
            assertThat(mail.calendar()).isNull();
            assertThat(mail.html()).contains("#224466", "https://example.org/logo.png", "11:00 (Asia/Colombo)");
        }
        verify(orders).delivered(tenant, order, OrderClient.Kind.CANCELLATION);
        verify(orders).delivered(tenant, order, OrderClient.Kind.REFUND);
    }

    @Test
    void expiredOrAcknowledgedOffersDoNotSendAndTheLinkUsesStoredDetails() {
        var token = UUID.randomUUID();
        var offering = UUID.randomUUID();
        var offer = new BookingClient.Offer("guest@example.org", "demo", offering, slot, 2, Instant.now().plusSeconds(7200), token);
        var expired = new BookingClient.Offer(offer.email(), "demo", offering, slot, 2, Instant.EPOCH, token);
        when(bookings.pending(tenant, order)).thenReturn(expired, offer, null);
        String invitation = event.replace("order.confirmed", "waitlist.offer-created").replace("orderId", "offerId");
        listener.waitlist(invitation);
        listener.waitlist(invitation);
        listener.waitlist(invitation);
        String link = "https://example.org/demo/" + offering + "#offer=" + order + "&token=" + token;
        verify(sender).send(eq(offer.email()), argThat(mail -> mail.plain().contains(link)
                && mail.html().contains(link.replace("&", "&amp;")) && mail.html().contains("2 spots")));
        verify(bookings).delivered(tenant, order);
    }

    @Test
    void failedRefundMailRemainsPending() {
        when(orders.pending(tenant, order, OrderClient.Kind.REFUND))
                .thenReturn(new OrderClient.Notice("test@example.org", java.math.BigDecimal.TEN, "USD"));
        doThrow(new IllegalStateException("offline")).when(sender).send(any(), any());
        var refund = event.replace("confirmed", "refunded");
        assertThatThrownBy(() -> listener.receive(refund)).isInstanceOf(IllegalStateException.class);
        verify(orders, never()).delivered(tenant, order, OrderClient.Kind.REFUND);
    }

    @Test
    void freeCancellationEscapesNamesAndOmitsUnsafeBranding() {
        var session = new BookingClient.Session("Studio\r\nDemo", "red;display:none", "javascript:alert(1)",
                "<Yoga>", start, "Asia/Colombo");
        var notice = new OrderClient.Notice("guest@example.org", java.math.BigDecimal.ZERO, "USD");
        var mail = EmailTemplates.notice(session, order, OrderClient.Kind.CANCELLATION, notice);
        assertThat(mail.subject()).doesNotContain("\r", "\n");
        assertThat(mail.html()).contains("No refund is due.", "&lt;Yoga&gt;", "#0f766e")
                .doesNotContain("<img", "<Yoga>", "display:none");
    }

    @Test
    void calendarUsesStableUidWithoutPrivateLink() {
        assertThat(ConfirmationListener.calendar(order, delivery, start))
                .contains("UID:" + order + "@spotlock.test\r\n")
                .endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n")
                .doesNotContain(delivery.token(), delivery.email());
    }
}
