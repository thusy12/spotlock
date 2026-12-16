package dev.spotlock.order.ticket;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class TicketSigner {
    private final byte[] secret;

    public TicketSigner(@Value("${spotlock.tickets.signing-key:}") String secret) {
        this.secret = secret.strip().getBytes(UTF_8);
        if (this.secret.length < 32) {
            throw new IllegalArgumentException("Set SPOTLOCK_TICKET_SIGNING_KEY to a random secret of at least 32 bytes");
        }
    }

    public String sign(UUID tenant, UUID order, UUID slot, UUID ticket) {

        String data = "v1." + tenant + "." + order + "." + slot + "." + ticket;
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return data + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(data.getBytes(UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public boolean verify(String payload, UUID tenant, UUID order, UUID slot, UUID ticket) {
        return payload != null && MessageDigest.isEqual(sign(tenant, order, slot, ticket).getBytes(UTF_8),
                payload.getBytes(UTF_8));
    }
}
