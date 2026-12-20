package dev.spotlock.notification;

import java.net.URI;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Currency;
import java.util.Locale;
import java.util.UUID;

import dev.spotlock.notification.BookingClient.Session;
import dev.spotlock.notification.EmailSender.Message;

final class EmailTemplates {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE, d MMM uuuu 'at' HH:mm", Locale.UK);

    private EmailTemplates() {}

    static Message confirmed(Session session, String link, String calendar) {
        return render(session, "Booking confirmed", "Open your tickets within 24 hours. Keep this link private.",
                "Open booking.ics to add the session to your calendar.", "View tickets", link, calendar);
    }

    static Message reminder(Session session, String link) {
        return render(session, "Can you still make it?", "Confirm your attendance or release your spots to the waitlist.",
                "Review your refund before releasing. This private link expires in 24 hours.",
                "Confirm or release", link, null);
    }

    static Message notice(Session session, UUID order, OrderClient.Kind kind, OrderClient.Notice notice) {
        String reference = "Booking reference " + order;
        String amount = money(notice);
        if (kind == OrderClient.Kind.REFUND) {
            return render(session, "Refund processed", "We refunded " + amount + " to your original payment method. "
                    + "Your bank may take a few days to show the credit.", reference, null, null, null);
        }
        String refund = notice.amount().signum() == 0 ? "No refund is due."
                : "Refund amount " + amount + ". We send a separate email when the refund is processed.";
        if (notice.offline() && notice.amount().signum() > 0) {
            refund = "Contact the venue for your in-person refund of " + amount + ".";
        }
        return render(session, "Booking cancelled", "Your tickets are no longer valid. " + refund,
                reference, null, null, null);
    }

    static Message offer(Session session, BookingClient.Offer offer, String link) {
        String spots = offer.quantity() == 1 ? "One spot is" : offer.quantity() + " spots are";
        return render(session, "Your waitlist offer", spots + " reserved for you until "
                        + local(offer.expiresAt(), session) + ". After that, the offer passes to the next guest.",
                "Accept to start checkout. You have up to eight minutes to complete your booking. Keep this link private.",
                "Review offer", link, null);
    }

    private static String local(Instant instant, Session session) {
        return DATE.withZone(ZoneId.of(session.zone())).format(instant) + " (" + session.zone() + ")";
    }

    private static String money(OrderClient.Notice notice) {
        var format = NumberFormat.getNumberInstance(Locale.UK);
        int digits = Currency.getInstance(notice.currency()).getDefaultFractionDigits();
        format.setMaximumFractionDigits(Math.max(digits, notice.amount().stripTrailingZeros().scale()));
        format.setMinimumFractionDigits(Math.max(0, digits));
        return notice.currency() + " " + format.format(notice.amount());
    }

    private static Message render(Session session, String heading, String description, String detail,
                                  String action, String url, String calendar) {
        String business = session.business().replaceAll("\\p{Cntrl}", " ").strip();
        String colour = session.colour() != null && session.colour().matches("#[0-9a-fA-F]{6}")
                ? session.colour() : "#0f766e";
        String logo = validLogo(session.logo())
                ? "<img width=\"80\" alt=\"\" src=\"" + escape(session.logo()) + "\">" : "";
        String when = local(session.startsAt(), session);
        String subject = heading + " | " + business;
        String plain = String.join("\r\n\r\n", subject, session.activity() + "\r\n" + when, description, detail)
                + (url == null ? "" : "\r\n\r\n" + action + "\r\n" + url);
        String button = url == null ? "" : """
                <p><a style="background:#153832;color:white;padding:12px 18px;border-radius:6px;display:inline-block"
                      href="%s">%s</a></p>
                """.formatted(escape(url), escape(action));
        String html = """
                <!doctype html><html lang="en"><body style="background:#f3f6f5;padding:16px">
                <main style="margin:auto;max-width:520px;background:white;border-top:6px solid %s;
                             padding:24px;font:16px/1.5 Arial,sans-serif;color:#19312d">
                %s<p><strong>%s</strong></p><h1 style="font-size:24px">%s</h1>
                <p><strong>%s</strong><br>%s</p><p>%s</p>
                <p style="overflow-wrap:anywhere">%s</p>%s</main></body></html>
                """.formatted(colour, logo, escape(business), escape(heading), escape(session.activity()),
                escape(when), escape(description), escape(detail), button);
        return new Message(subject, plain, html, calendar);
    }

    private static boolean validLogo(String logo) {
        if (logo == null) {
            return false;
        }
        try {
            URI uri = URI.create(logo);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
