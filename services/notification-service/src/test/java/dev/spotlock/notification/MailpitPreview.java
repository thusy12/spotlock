package dev.spotlock.notification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;

// Opt-in fixture. Run with -Dtest=MailpitPreview against local Mailpit only.
class MailpitPreview {
    @Test
    void sendExamples() {
        var smtp = new JavaMailSenderImpl();
        smtp.setHost("127.0.0.1");
        smtp.setPort(1025);
        var sender = new MailpitSender(smtp);
        var session = new BookingClient.Session("Demo Studio", "#23568a", "https://example.org/studio.png",
                "Pottery workshop", Instant.now().plusSeconds(129600), "Asia/Colombo");
        var recipient = "day37@example.test";
        var order = UUID.randomUUID();
        var notice = new OrderClient.Notice(recipient, new BigDecimal("4500.00"), "LKR");
        sender.send(recipient, EmailTemplates.notice(session, order, OrderClient.Kind.CANCELLATION, notice));
        sender.send(recipient, EmailTemplates.notice(session, order, OrderClient.Kind.REFUND, notice));
        var offer = new BookingClient.Offer(recipient, "demo-studio", UUID.randomUUID(), UUID.randomUUID(), 2,
                Instant.now().plusSeconds(7200), UUID.randomUUID());
        sender.send(recipient, EmailTemplates.offer(session, offer, "http://localhost:5173/demo-studio/"
                + offer.offeringId() + "#offer=" + UUID.randomUUID() + "&token=" + offer.token()));
    }
}
