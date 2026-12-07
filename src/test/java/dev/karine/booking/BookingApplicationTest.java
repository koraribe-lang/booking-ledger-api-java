package dev.karine.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(BookingApplicationTest.FixedTime.class)
class BookingApplicationTest {
    @Autowired private TestRestTemplate http;

    @TestConfiguration
    static class FixedTime {
        @Bean @Primary
        Clock fixedClock() { return Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneOffset.UTC); }
    }

    @Test
    void realServerCreatesReplaysAndRejectsFractionalUnits() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", "real-server");
        String body = "{\"resourceId\":\"demo-room\",\"units\":1,\"guestReference\":\"fake-http\"}";
        ResponseEntity<Map> first = http.postForEntity("/api/reservations", new HttpEntity<>(body, headers), Map.class);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getBody().get("createdAt")).isEqualTo("2026-01-15T10:00:00Z");
        ResponseEntity<Map> replay = http.postForEntity("/api/reservations", new HttpEntity<>(body, headers), Map.class);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getHeaders().getFirst("Idempotency-Replayed")).isEqualTo("true");
        assertThat(replay.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        ResponseEntity<Map> invalid = http.postForEntity("/api/reservations",
                new HttpEntity<>(body.replace("\"units\":1", "\"units\":1.5"), headers), Map.class);
        assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalid.getBody().get("code")).isEqualTo("MALFORMED_JSON");
        assertThat(http.getForObject("/api/inventory/demo-room", Map.class).get("reserved")).isEqualTo(1);
    }
}
