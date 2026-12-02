package com.incidentanalyzer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end flow on the embedded profile: authenticate → ingest an error burst → detection raises an incident →
 * analysis falls back to rule-based (AI service intentionally unreachable) → lifecycle with validation → audit.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:flow;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        "app.ai.service-url=http://127.0.0.1:9",
        "app.ai.timeout=PT2S",
        "app.ai.auto-analyze-delay=PT0S",
        "app.demo.background-traffic=false",
})
@AutoConfigureMockMvc
class IncidentFlowIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void endToEndIncidentFlow() throws Exception {
        // --- security
        mvc.perform(get("/api/v1/incidents")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"engineer@incident-analyzer.dev\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized());
        String viewer = login("viewer@incident-analyzer.dev", "Viewer#2026");
        mvc.perform(post("/api/v1/logs").header("Authorization", viewer).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        String engineer = login("engineer@incident-analyzer.dev", "Engineer#2026");

        // --- ingestion with one malformed event (quarantined, not dropped)
        String service = "checkout-" + UUID.randomUUID().toString().substring(0, 6);
        Instant now = Instant.now();
        List<Map<String, Object>> batch = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            batch.add(Map.of("timestamp", now.minusSeconds(30 - i).toString(), "service", service, "level", "ERROR",
                    "message", "Payment gateway timed out after 5000ms for order " + (1000 + i),
                    "exceptionType", "java.net.SocketTimeoutException", "httpStatus", 504, "traceId", "trace-" + i));
        }
        batch.add(Map.of("service", service, "message", "no timestamp here"));
        JsonNode ingest = json(mvc.perform(post("/api/v1/logs/batch").header("Authorization", engineer)
                .header("Idempotency-Key", "batch-1").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(batch))).andExpect(status().isAccepted()).andReturn());
        assertThat(ingest.get("accepted").asInt()).isEqualTo(14);
        assertThat(ingest.get("rejected").asInt()).isEqualTo(1);

        // Idempotent retry returns the original result without re-ingesting.
        JsonNode retry = json(mvc.perform(post("/api/v1/logs/batch").header("Authorization", engineer)
                .header("Idempotency-Key", "batch-1").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(batch))).andExpect(status().isAccepted()).andReturn());
        assertThat(retry.get("accepted").asInt()).isEqualTo(14);

        // --- detection raises an incident for the service
        JsonNode incident = await(() -> json(mvc.perform(get("/api/v1/incidents").param("q", service).param("active", "true")
                .header("Authorization", engineer)).andReturn()), n -> n.get("items").size() > 0).get("items").get(0);
        assertThat(incident.get("title").asText()).contains(service);
        assertThat(incident.get("severity").asText()).startsWith("SEV");
        String id = incident.get("id").asText();

        // --- analysis completes in degraded (rule-based) mode because the AI service is unreachable
        JsonNode analysis = await(() -> json(mvc.perform(get("/api/v1/incidents/" + id + "/analyses").header("Authorization", engineer)).andReturn()),
                n -> n.size() > 0 && "COMPLETED".equals(n.get(0).get("status").asText())).get(0);
        assertThat(analysis.get("degraded").asBoolean()).isTrue();
        assertThat(analysis.get("provider").asText()).isEqualTo("rule-based");
        assertThat(analysis.get("summary").asText()).isNotBlank();

        // --- lifecycle: resolving requires a summary; viewers cannot change status
        mvc.perform(patch("/api/v1/incidents/" + id + "/status").header("Authorization", viewer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACKNOWLEDGED\"}")).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/incidents/" + id + "/status").header("Authorization", engineer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACKNOWLEDGED\"}")).andExpect(status().isOk());
        mvc.perform(patch("/api/v1/incidents/" + id + "/status").header("Authorization", engineer)
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"RESOLVED\"}")).andExpect(status().isBadRequest());
        JsonNode resolved = json(mvc.perform(patch("/api/v1/incidents/" + id + "/status").header("Authorization", engineer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"RESOLVED\",\"resolutionSummary\":\"Raised gateway timeout and failed over\"}"))
                .andExpect(status().isOk()).andReturn());
        assertThat(resolved.get("incident").get("status").asText()).isEqualTo("RESOLVED");
        assertThat(resolved.get("incident").get("assignee").get("displayName").asText()).isEqualTo("Sam Engineer");

        // --- timeline and audit trail
        JsonNode timeline = json(mvc.perform(get("/api/v1/incidents/" + id + "/timeline").header("Authorization", engineer)).andReturn());
        assertThat(timeline.get("events").size()).isGreaterThanOrEqualTo(10);
        assertThat(timeline.get("activity").toString()).contains("STATUS_CHANGED", "ANALYSIS_COMPLETED");

        mvc.perform(get("/api/v1/audit").header("Authorization", engineer)).andExpect(status().isForbidden());
        String admin = login("admin@incident-analyzer.dev", "Admin#2026");
        JsonNode audit = json(mvc.perform(get("/api/v1/audit").param("resourceId", id).header("Authorization", admin)).andReturn());
        assertThat(audit.get("items").toString()).contains("INCIDENT_CREATED", "INCIDENT_STATUS_CHANGED", "AI_ANALYSIS_COMPLETED");

        JsonNode quarantine = json(mvc.perform(get("/api/v1/logs/quarantine").header("Authorization", engineer)).andReturn());
        assertThat(quarantine.get("items").toString()).contains("Missing required field: timestamp");
    }

    private String login(String email, String password) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return "Bearer " + json(r).get("accessToken").asText();
    }

    private JsonNode json(MvcResult r) throws Exception {
        return mapper.readTree(r.getResponse().getContentAsString());
    }

    private interface Check { JsonNode get() throws Exception; }

    private static JsonNode await(Check check, Predicate<JsonNode> done) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            last = check.get();
            if (done.test(last)) return last;
            Thread.sleep(250);
        }
        throw new AssertionError("Condition not met in time; last response: " + last);
    }
}
