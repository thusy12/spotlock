package dev.spotlock.notification;

import jakarta.mail.internet.InternetAddress;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
class MailpitSender implements EmailSender {
    private final JavaMailSender mail;

    MailpitSender(JavaMailSender mail) {
        this.mail = mail;
    }

    @Override
    public void send(String recipient, Message content) {
        mail.send(message -> {
            var helper = new MimeMessageHelper(message, true, UTF_8.name());
            helper.setFrom("tickets@spotlock.test");
            helper.setTo(new InternetAddress(recipient, true));
            helper.setSubject(content.subject());
            helper.setText(content.plain(), content.html());
            if (content.calendar() != null) {
                helper.addAttachment("booking.ics", new ByteArrayResource(content.calendar().getBytes(UTF_8)),
                        "text/calendar; charset=UTF-8; method=PUBLISH");
            }
        });
    }
}
