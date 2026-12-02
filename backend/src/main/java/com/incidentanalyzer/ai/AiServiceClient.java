package com.incidentanalyzer.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.incidentanalyzer.common.AppProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * HTTP client for the Python AI service (ADR-004). The AI service owns prompts, redaction, model providers and
 * output validation; this side owns data access and decides what evidence the model may see.
 */
@Component
public class AiServiceClient {

    private static final Logger log = LoggerFactory.getLogger(AiServiceClient.class);

    public record EventDto(String eventId, Instant timestamp, String service, String level, String message,
                           String exceptionType, Integer httpStatus, String endpoint, String traceId, String relation) {}

    public record KnowledgeDto(String sourceId, String documentId, String title, String content, double score) {}

    public record ServiceEdge(String service, List<String> dependsOn) {}

    public record IncidentDto(String id, String key, String title, String severity, String status, Instant startedAt,
                              String primaryService, List<String> affectedServices, Map<String, Object> signals,
                              String detectionHypothesis) {}

    public record AnalyzeRequest(IncidentDto incident, List<EventDto> events, List<KnowledgeDto> knowledge,
                                 List<ServiceEdge> serviceGraph) {}

    public record AnalyzeResponse(JsonNode analysis, String provider, String model, String promptVersion,
                                  Long latencyMs, Integer inputTokens, Integer outputTokens, Boolean degraded,
                                  List<String> warnings) {}

    public record EmbedResponse(String model, int dimensions, List<float[]> embeddings) {}

    private final RestClient client;
    private final RestClient healthClient;
    private final Timer analyzeTimer;

    public AiServiceClient(AppProperties props, MeterRegistry meters) {
        // HTTP/1.1: the default h2c upgrade attempt is rejected by many plain-HTTP servers (uvicorn included).
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3)).build();
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(http);
        rf.setReadTimeout(props.ai().timeout());
        this.client = RestClient.builder().baseUrl(props.ai().serviceUrl()).requestFactory(rf).build();
        JdkClientHttpRequestFactory quick = new JdkClientHttpRequestFactory(http);
        quick.setReadTimeout(Duration.ofSeconds(3));
        this.healthClient = RestClient.builder().baseUrl(props.ai().serviceUrl()).requestFactory(quick).build();
        this.analyzeTimer = Timer.builder("analyzer.ai.analyze.latency").register(meters);
    }

    public AnalyzeResponse analyze(AnalyzeRequest request) {
        return analyzeTimer.record(() -> client.post().uri("/v1/analyze")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(AnalyzeResponse.class));
    }

    public EmbedResponse embed(List<String> texts) {
        return client.post().uri("/v1/embed")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("texts", texts))
                .retrieve()
                .body(EmbedResponse.class);
    }

    /** Returns the AI service's health payload, or null when it is unreachable. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> health() {
        try {
            return healthClient.get().uri("/health").retrieve().body(Map.class);
        } catch (RuntimeException e) {
            log.debug("AI service health check failed: {}", e.getMessage());
            return null;
        }
    }
}
