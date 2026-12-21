package dev.spotlock.waitingroom;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class AdmissionPass {
    private final byte[] secret;

    AdmissionPass(@Value("${SPOTLOCK_ADMISSION_SECRET:}") String key) {
        secret = key.getBytes(StandardCharsets.UTF_8);
    }

    void requireConfigured() {
        if (secret.length < 32) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Flash sales need an admission key.");
        }
    }

    String issue(UUID sale, UUID visitor, String tenant, String offering, int limit, Instant issued, Instant expiry) {
        requireConfigured();
        var claims = new JWTClaimsSet.Builder().issuer("https://waiting-room.spotlock.invalid").audience("spotlock-holds")
                .subject(visitor.toString()).claim("sale", sale.toString()).claim("tenant", tenant)
                .claim("offering", offering).claim("limit", limit)
                .issueTime(Date.from(issued)).expirationTime(Date.from(expiry)).build();
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            token.sign(new MACSigner(secret));
            return token.serialize();
        } catch (JOSEException failure) {
            throw new IllegalStateException("Could not issue an admission pass", failure);
        }
    }
}
