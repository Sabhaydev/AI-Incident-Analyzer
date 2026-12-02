package com.incidentanalyzer.audit;

import com.incidentanalyzer.common.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    public record AuditEventDto(UUID id, Instant timestamp, String actor, String action, String resourceType,
                                String resourceId, String outcome, String ip, Map<String, Object> metadata) {
        static AuditEventDto from(AuditEvent a) {
            return new AuditEventDto(a.getId(), a.getTimestamp(), a.getActorEmail(), a.getAction(), a.getResourceType(),
                    a.getResourceId(), a.getOutcome(), a.getIp(), a.getMetadata());
        }
    }

    private final AuditRepository repository;

    public AuditController(AuditRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public PageResponse<AuditEventDto> list(@RequestParam(required = false) String action,
                                            @RequestParam(required = false) String resourceType,
                                            @RequestParam(required = false) String resourceId,
                                            @RequestParam(required = false) String actor,
                                            @RequestParam(defaultValue = "0") int page,
                                            @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(repository.search(blankToNull(action), blankToNull(resourceType), blankToNull(resourceId),
                blankToNull(actor), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200))), AuditEventDto::from);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
