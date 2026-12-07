package dev.karine.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class BookingHttpTest {
    private static final String BODY = "{\"resourceId\":\"demo-room\",\"units\":1,\"guestReference\":\"fake-guest-01\"}";
    private MockMvc mvc;
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper().findAndRegisterModules()
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(com.fasterxml.jackson.databind.DeserializationFeature.ACCEPT_FLOAT_AS_INT);
        mapper.addMixIn(org.springframework.http.ProblemDetail.class,
                org.springframework.http.converter.json.ProblemDetailJacksonMixin.class);
        BookingLedger ledger = new BookingLedger(Clock.fixed(Instant.parse("2026-01-15T10:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new BookingController(ledger))
                .setControllerAdvice(new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper)).build();
    }

    @Test
    void createAndReplayExposeStatusHeadersAndSameId() throws Exception {
        var created = mvc.perform(post("/api/reservations").header("Idempotency-Key", "same")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(header().string("Idempotency-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("ACTIVE")).andReturn();
        JsonNode body = mapper.readTree(created.getResponse().getContentAsString());
        String id = body.get("id").asText();
        assertThat(created.getResponse().getHeader("Location")).isEqualTo("/api/reservations/" + id);
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "same")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(id));
        mvc.perform(get("/api/reservations/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
        mvc.perform(delete("/api/reservations/" + id)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(delete("/api/reservations/" + id)).andExpect(status().isOk());
        mvc.perform(get("/api/inventory/demo-room")).andExpect(jsonPath("$.available").value(2));
    }

    @Test
    void mismatchHasProblemDetailsAndNoExtraAllocation() throws Exception {
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "same").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "same")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("fake-guest-01", "fake-other")))
                .andExpect(status().isConflict()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_MISMATCH"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.type").value("urn:booking-ledger:problem:idempotency-mismatch"));
        mvc.perform(get("/api/inventory/demo-room")).andExpect(jsonPath("$.reserved").value(1));
    }

    @Test
    void soldOutIsConflictNotServerError() throws Exception {
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "full")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("\"units\":1", "\"units\":2")))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "next").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SOLD_OUT"));
    }

    @Test
    void missingHeaderIsBadRequest() throws Exception {
        mvc.perform(post("/api/reservations").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MISSING_HEADER"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "bad key"})
    void invalidHeaderIsBadRequest(String key) throws Exception {
        mvc.perform(post("/api/reservations").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_IDEMPOTENCY_KEY"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"resourceId\":\"demo-room\",\"units\":0,\"guestReference\":\"fake\"}",
            "{\"resourceId\":\"demo-room\",\"units\":-1,\"guestReference\":\"fake\"}",
            "{\"resourceId\":\"demo-room\",\"units\":101,\"guestReference\":\"fake\"}",
            "{\"resourceId\":\"demo-room\",\"guestReference\":\"fake\"}",
            "{\"resourceId\":\"demo-room\",\"units\":1,\"guestReference\":\" \"}",
            "{\"resourceId\":\"BAD ID\",\"units\":1,\"guestReference\":\"fake\"}"
    })
    void invalidFieldsAreBadRequest(String body) throws Exception {
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "bad").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/inventory/demo-room")).andExpect(jsonPath("$.reserved").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{broken", "{} trailing", "{\"resourceId\":\"demo-room\",\"units\":1,\"guestReference\":\"fake\",\"typo\":true}", "{\"resourceId\":\"demo-room\",\"units\":1.5,\"guestReference\":\"fake\"}"})
    void malformedOrUnknownFieldsAreRejected(String body) throws Exception {
        mvc.perform(post("/api/reservations").header("Idempotency-Key", "bad").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_JSON"));
    }

    @Test
    void missingResourcesAndInvalidUuidAreExplicit() throws Exception {
        mvc.perform(get("/api/inventory/missing")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        mvc.perform(get("/api/reservations/00000000-0000-0000-0000-000000000000"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("RESERVATION_NOT_FOUND"));
        mvc.perform(get("/api/reservations/not-a-uuid")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_IDENTIFIER"));
    }
}
