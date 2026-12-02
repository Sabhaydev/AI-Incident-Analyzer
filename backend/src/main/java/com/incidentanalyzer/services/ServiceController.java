package com.incidentanalyzer.services;

import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.common.BadRequestException;
import com.incidentanalyzer.common.ConflictException;
import com.incidentanalyzer.common.NotFoundException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/services")
public class ServiceController {

    public record ServiceDto(UUID id, String name, String environment, String ownerTeam, MonitoredService.Criticality criticality,
                             String description, Map<String, Object> detectionConfig, Instant lastSeenAt,
                             List<Ref> dependsOn, List<Ref> dependents, ServiceHealthService.ServiceStats stats) {}

    public record Ref(UUID id, String name) {}

    public record GraphNode(UUID id, String name, String environment, MonitoredService.Criticality criticality,
                            ServiceHealthService.Health health, double errorRate, int activeIncidents) {}

    public record GraphEdge(UUID from, UUID to) {}

    public record Graph(List<GraphNode> nodes, List<GraphEdge> edges) {}

    public record CreateServiceRequest(@NotBlank @Size(max = 120) @Pattern(regexp = "[a-z0-9][a-z0-9._-]*") String name,
                                       @NotBlank @Size(max = 40) @Pattern(regexp = "[a-z0-9._-]+") String environment,
                                       @Size(max = 120) String ownerTeam, MonitoredService.Criticality criticality,
                                       @Size(max = 2000) String description) {}

    public record UpdateServiceRequest(@Size(max = 120) String ownerTeam, MonitoredService.Criticality criticality,
                                       @Size(max = 2000) String description, Map<String, Object> detectionConfig) {}

    public record DependencyRequest(UUID dependsOnId) {}

    private final MonitoredServiceRepository services;
    private final ServiceDependencyRepository dependencies;
    private final ServiceRegistry registry;
    private final ServiceHealthService health;
    private final AuditService audit;

    public ServiceController(MonitoredServiceRepository services, ServiceDependencyRepository dependencies,
                             ServiceRegistry registry, ServiceHealthService health, AuditService audit) {
        this.services = services;
        this.dependencies = dependencies;
        this.registry = registry;
        this.health = health;
        this.audit = audit;
    }

    @GetMapping
    public List<ServiceDto> list(@RequestParam(defaultValue = "15") int windowMinutes) {
        var stats = health.stats(Duration.ofMinutes(Math.min(Math.max(windowMinutes, 1), 24 * 60)));
        return registry.allCached().stream()
                .sorted(Comparator.comparing(MonitoredService::getName))
                .map(s -> toDto(s, stats.get(s.getId())))
                .toList();
    }

    @GetMapping("/{id}")
    public ServiceDto get(@PathVariable UUID id) {
        MonitoredService s = registry.find(id).orElseThrow(() -> new NotFoundException("Service", id));
        return toDto(s, health.stats(Duration.ofMinutes(15)).get(id));
    }

    @GetMapping("/graph")
    public Graph graph() {
        var stats = health.stats(Duration.ofMinutes(15));
        var g = registry.graph();
        List<GraphNode> nodes = registry.allCached().stream().sorted(Comparator.comparing(MonitoredService::getName)).map(s -> {
            var st = stats.get(s.getId());
            return new GraphNode(s.getId(), s.getName(), s.getEnvironment(), s.getCriticality(),
                    st == null ? ServiceHealthService.Health.IDLE : st.health(), st == null ? 0 : st.errorRate(),
                    st == null ? 0 : st.activeIncidents());
        }).toList();
        List<GraphEdge> edges = g.upstream().entrySet().stream()
                .flatMap(e -> e.getValue().stream().map(to -> new GraphEdge(e.getKey(), to))).toList();
        return new Graph(nodes, edges);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public ServiceDto create(@Valid @RequestBody CreateServiceRequest req) {
        if (services.findByNameAndEnvironment(req.name(), req.environment()).isPresent()) {
            throw new ConflictException("Service " + req.name() + " already exists in " + req.environment());
        }
        MonitoredService s = new MonitoredService(req.name(), req.environment(),
                req.criticality() == null ? MonitoredService.Criticality.MEDIUM : req.criticality());
        s.setOwnerTeam(req.ownerTeam());
        s.setDescription(req.description());
        services.save(s);
        registry.cache(s);
        audit.record("SERVICE_CREATED", "Service", s.getId().toString(), Map.of("name", s.getName(), "environment", s.getEnvironment()));
        return toDto(s, null);
    }

    @PatchMapping("/{id}")
    @Transactional
    public ServiceDto update(@PathVariable UUID id, @Valid @RequestBody UpdateServiceRequest req) {
        MonitoredService s = services.findById(id).orElseThrow(() -> new NotFoundException("Service", id));
        if (req.ownerTeam() != null) s.setOwnerTeam(req.ownerTeam().isBlank() ? null : req.ownerTeam().trim());
        if (req.criticality() != null) s.setCriticality(req.criticality());
        if (req.description() != null) s.setDescription(req.description().trim());
        if (req.detectionConfig() != null) s.setDetectionConfig(validateDetectionConfig(req.detectionConfig()));
        registry.cache(s);
        audit.record("SERVICE_UPDATED", "Service", id.toString(), Map.of("name", s.getName(),
                "criticality", s.getCriticality(), "detectionConfig", String.valueOf(s.getDetectionConfig())));
        return toDto(s, null);
    }

    @PostMapping("/{id}/dependencies")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public ServiceDto addDependency(@PathVariable UUID id, @RequestBody DependencyRequest req) {
        MonitoredService s = registry.find(id).orElseThrow(() -> new NotFoundException("Service", id));
        MonitoredService target = registry.find(req.dependsOnId()).orElseThrow(() -> new NotFoundException("Service", req.dependsOnId()));
        if (s.getId().equals(target.getId())) throw new BadRequestException("A service cannot depend on itself");
        if (registry.graph().isUpstreamOf(s.getId(), target.getId())) {
            throw new BadRequestException("This dependency would create a cycle: " + target.getName() + " already depends on " + s.getName());
        }
        if (!dependencies.existsByServiceIdAndDependsOnId(id, target.getId())) {
            dependencies.save(new ServiceDependency(id, target.getId()));
            audit.record("SERVICE_DEPENDENCY_ADDED", "Service", id.toString(), Map.of("service", s.getName(), "dependsOn", target.getName()));
        }
        dependencies.flush();
        registry.reloadGraph();
        return toDto(s, null);
    }

    @DeleteMapping("/{id}/dependencies/{dependsOnId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void removeDependency(@PathVariable UUID id, @PathVariable UUID dependsOnId) {
        dependencies.findByServiceIdAndDependsOnId(id, dependsOnId).ifPresent(d -> {
            dependencies.delete(d);
            dependencies.flush();
            audit.record("SERVICE_DEPENDENCY_REMOVED", "Service", id.toString(),
                    Map.of("service", registry.nameOf(id), "dependsOn", registry.nameOf(dependsOnId)));
        });
        registry.reloadGraph();
    }

    private ServiceDto toDto(MonitoredService s, ServiceHealthService.ServiceStats stats) {
        var g = registry.graph();
        List<Ref> deps = g.dependenciesOf(s.getId()).stream().map(x -> new Ref(x, registry.nameOf(x)))
                .sorted(Comparator.comparing(Ref::name)).toList();
        List<Ref> dependents = g.dependentsOf(s.getId()).stream().map(x -> new Ref(x, registry.nameOf(x)))
                .sorted(Comparator.comparing(Ref::name)).toList();
        return new ServiceDto(s.getId(), s.getName(), s.getEnvironment(), s.getOwnerTeam(), s.getCriticality(),
                s.getDescription(), s.getDetectionConfig(), s.getLastSeenAt(), deps, dependents, stats);
    }

    private static final java.util.Set<String> CONFIG_KEYS = java.util.Set.of("enabled", "errorBurstThreshold", "http5xxThreshold",
            "repeatedFingerprintThreshold", "baselineMultiplier", "baselineMinErrors", "latencyP95ThresholdMs");

    private static Map<String, Object> validateDetectionConfig(Map<String, Object> cfg) {
        for (var e : cfg.entrySet()) {
            if (!CONFIG_KEYS.contains(e.getKey())) throw new BadRequestException("Unknown detection setting: " + e.getKey());
            if (e.getKey().equals("enabled")) {
                if (!(e.getValue() instanceof Boolean)) throw new BadRequestException("enabled must be true or false");
            } else if (!(e.getValue() instanceof Number n) || n.doubleValue() <= 0 || n.doubleValue() > 1_000_000) {
                throw new BadRequestException(e.getKey().toLowerCase(Locale.ROOT) + " must be a positive number");
            }
        }
        return cfg.isEmpty() ? null : cfg;
    }
}
