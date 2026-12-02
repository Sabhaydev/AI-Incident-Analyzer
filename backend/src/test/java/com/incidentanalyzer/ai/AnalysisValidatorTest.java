package com.incidentanalyzer.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnalysisValidatorTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void dropsUngroundedCitationsAndForcesApprovalForProductionChanges() throws Exception {
        var json = mapper.readTree("""
                {"summary":"DB pool exhausted","severity":"SEV1","probableRootCause":"payments-db pool","confidence":1.7,
                 "affectedServices":["payments-db","invented-service"],
                 "evidence":[{"eventId":"e1","reason":"first"},{"eventId":"hallucinated","reason":"?"}],
                 "alternativeHypotheses":["traffic spike"],
                 "recommendations":[
                   {"action":"Restart payment-service","risk":"LOW","requiresApproval":false,"sourceIds":["k1","nope"]},
                   {"action":"Check SHOW POOLS on PgBouncer","risk":"LOW","requiresApproval":false}],
                 "sources":[{"sourceId":"k1","reason":"runbook"},{"sourceId":"nope","reason":"?"}]}
                """);

        AnalysisResult r = AnalysisValidator.validate(json, Set.of("e1", "e2"), Map.of("k1", "Runbook"), List.of("payments-db"));

        assertThat(r.confidence()).isEqualTo(1.0);
        assertThat(r.affectedServices()).containsExactly("payments-db");
        assertThat(r.evidence()).extracting(e -> e.get("eventId")).containsExactly("e1");
        assertThat(r.sources()).extracting(s -> s.get("sourceId")).containsExactly("k1");
        Map<String, Object> restart = r.recommendations().getFirst();
        assertThat(restart.get("requiresApproval")).isEqualTo(true);
        assertThat(restart.get("risk")).isEqualTo("MEDIUM");
        assertThat(restart.get("sourceIds")).isEqualTo(List.of("k1"));
        assertThat(r.recommendations().get(1).get("requiresApproval")).isEqualTo(false);
    }

    @Test
    void rejectsOutputThatViolatesTheSchema() throws Exception {
        assertThatThrownBy(() -> AnalysisValidator.validate(mapper.readTree("{\"summary\":\"x\",\"severity\":\"CRITICAL\",\"probableRootCause\":\"y\",\"confidence\":0.5}"),
                Set.of(), Map.of(), List.of())).isInstanceOf(AnalysisValidator.InvalidAnalysisException.class);
        assertThatThrownBy(() -> AnalysisValidator.validate(mapper.readTree("{\"severity\":\"SEV1\",\"confidence\":0.5}"),
                Set.of(), Map.of(), List.of())).isInstanceOf(AnalysisValidator.InvalidAnalysisException.class);
    }
}
