package dev.spotlock.ai;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
class BookingReports {
    record Access(UUID tenantId, Set<String> scopes) {}
    record Slot(UUID id, String name, String startsAt, String endsAt, int capacity, int sold, int held, String status) {}
    record Report(String timeZone, LocalDate from, LocalDate to, List<Slot> slots) {}
    record Queue(long groups, long spots) {}

    private final RestClient client;

    BookingReports(@Value("${SPOTLOCK_BOOKING_URL:http://localhost:8082}") String base) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(4000);
        client = RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    Access access(String key) {
        return read("/internal/api-key", key, Access.class);
    }

    Report sessions(String key, LocalDate from, LocalDate to) {
        var query = from == null ? "" : "?from=" + from + "&to=" + to;
        return read("/api/slots" + query, key, Report.class);
    }

    Slot details(String key, UUID id) {
        return read("/api/slots/" + id, key, Slot.class);
    }

    Queue waitlist(String key, UUID id) {
        return read("/api/slots/" + id + "/waitlist", key, Queue.class);
    }

    private <T> T read(String path, String key, Class<T> type) {
        try {
            T body = client.get().uri(path).header("X-API-Key", key).retrieve().body(type);
            if (body != null) {
                return body;
            }
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().is4xxClientError()) {
                throw new ResponseStatusException(ex.getStatusCode());
            }
        } catch (RestClientException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
    }
}
