package com.incidentanalyzer.incidents;

import java.util.UUID;

/** Domain events published by {@link IncidentService} (consumed after commit). */
public final class IncidentEvents {
    private IncidentEvents() {}

    public record Created(UUID incidentId, String key, String severity) {}

    public record StatusChanged(UUID incidentId, Incident.Status from, Incident.Status to) {}

    public record Updated(UUID incidentId) {}
}
