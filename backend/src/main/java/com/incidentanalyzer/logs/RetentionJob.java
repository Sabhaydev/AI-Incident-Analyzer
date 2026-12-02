package com.incidentanalyzer.logs;

import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.common.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

/** Deletes log events older than the configured retention, keeping any event that is incident evidence. */
@Component
class RetentionJob {

    private static final Logger log = LoggerFactory.getLogger(RetentionJob.class);

    private final LogEventRepository logs;
    private final AppProperties props;
    private final AuditService audit;

    RetentionJob(LogEventRepository logs, AppProperties props, AuditService audit) {
        this.logs = logs;
        this.props = props;
        this.audit = audit;
    }

    @Scheduled(cron = "0 17 * * * *")
    @Transactional
    void purge() {
        Instant cutoff = Instant.now().minus(props.retention().logEvents());
        int deleted = logs.deleteOlderThan(cutoff);
        if (deleted > 0) {
            log.info("Retention: deleted {} log events older than {}", deleted, cutoff);
            audit.recordSystem("LOG_RETENTION_PURGE", "LogEvent", null, Map.of("deleted", deleted, "cutoff", cutoff.toString()));
        }
    }
}
