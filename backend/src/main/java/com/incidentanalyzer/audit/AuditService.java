package com.incidentanalyzer.audit;

import com.incidentanalyzer.auth.CurrentUser;
import com.incidentanalyzer.users.User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Append-only audit trail for security-sensitive and business-relevant actions.
 * Each record is written in its own transaction so a failed business operation still leaves a trace.
 */
@Service
public class AuditService {

    private final AuditRepository repository;

    public AuditService(AuditRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String action, String resourceType, String resourceId, Map<String, ?> metadata) {
        repository.save(new AuditEvent(CurrentUser.id(), CurrentUser.email(), action, resourceType, resourceId,
                "SUCCESS", clientIp(), copy(metadata)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFor(User user, String action, String resourceType, String resourceId, Map<String, ?> metadata, String ip) {
        repository.save(new AuditEvent(user.getId(), user.getEmail(), action, resourceType, resourceId,
                "SUCCESS", ip, copy(metadata)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordAnonymous(String action, String attemptedEmail, String ip) {
        repository.save(new AuditEvent(null, attemptedEmail, action, "User", null, "FAILURE", ip, null));
    }

    /** System-initiated actions (detection engine, scheduled jobs). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordSystem(String action, String resourceType, String resourceId, Map<String, ?> metadata) {
        repository.save(new AuditEvent(null, "system", action, resourceType, resourceId, "SUCCESS", null, copy(metadata)));
    }

    private static Map<String, Object> copy(Map<String, ?> metadata) {
        if (metadata == null || metadata.isEmpty()) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        metadata.forEach((k, v) -> out.put(k, v instanceof Enum<?> e ? e.name() : v));
        return out;
    }

    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest().getRemoteAddr();
        }
        return null;
    }
}
