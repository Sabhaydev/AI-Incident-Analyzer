package com.incidentanalyzer.services;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service catalogue plus an in-memory copy of the dependency graph used on the hot path
 * (detection and correlation). The graph is small and rebuilt whenever an edge changes.
 */
@Component
public class ServiceRegistry {

    private final MonitoredServiceRepository services;
    private final ServiceDependencyRepository dependencies;
    private final TransactionTemplate tx;

    private final Map<String, UUID> idsByKey = new ConcurrentHashMap<>();
    private final Map<UUID, MonitoredService> byId = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> pendingLastSeen = new ConcurrentHashMap<>();
    private volatile Graph graph = new Graph(Map.of(), Map.of());

    public ServiceRegistry(MonitoredServiceRepository services, ServiceDependencyRepository dependencies,
                           PlatformTransactionManager txManager) {
        this.services = services;
        this.dependencies = dependencies;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        services.findAll().forEach(this::cache);
        reloadGraph();
    }

    /** Returns the service for (name, environment), registering it on first sight. */
    public MonitoredService resolve(String name, String environment) {
        String key = name + '|' + environment;
        UUID id = idsByKey.get(key);
        if (id != null && byId.containsKey(id)) return byId.get(id);
        synchronized (this) {
            Optional<MonitoredService> existing = services.findByNameAndEnvironment(name, environment);
            MonitoredService svc = existing.orElseGet(() -> {
                try {
                    return tx.execute(s -> services.save(new MonitoredService(name, environment, MonitoredService.Criticality.MEDIUM)));
                } catch (DataIntegrityViolationException race) {
                    return services.findByNameAndEnvironment(name, environment).orElseThrow();
                }
            });
            cache(svc);
            return svc;
        }
    }

    public Optional<MonitoredService> find(UUID id) {
        MonitoredService cached = byId.get(id);
        if (cached != null) return Optional.of(cached);
        return services.findById(id).map(s -> { cache(s); return s; });
    }

    public String nameOf(UUID id) {
        return id == null ? null : find(id).map(MonitoredService::getName).orElse("unknown");
    }

    public java.util.Collection<MonitoredService> allCached() {
        return byId.values();
    }

    public void cache(MonitoredService svc) {
        idsByKey.put(svc.getName() + '|' + svc.getEnvironment(), svc.getId());
        byId.put(svc.getId(), svc);
    }

    public void markSeen(UUID serviceId, Instant at) {
        pendingLastSeen.merge(serviceId, at, (a, b) -> a.isAfter(b) ? a : b);
    }

    @Scheduled(fixedDelay = 15_000)
    void flushLastSeen() {
        if (pendingLastSeen.isEmpty()) return;
        Map<UUID, Instant> batch = new HashMap<>(pendingLastSeen);
        batch.keySet().forEach(pendingLastSeen::remove);
        tx.executeWithoutResult(s -> services.findAllById(batch.keySet()).forEach(svc -> {
            Instant seen = batch.get(svc.getId());
            if (svc.getLastSeenAt() == null || seen.isAfter(svc.getLastSeenAt())) svc.setLastSeenAt(seen);
            cache(svc);
        }));
    }

    // ---------------------------------------------------------------- dependency graph

    public Graph graph() {
        return graph;
    }

    public synchronized void reloadGraph() {
        Map<UUID, Set<UUID>> up = new HashMap<>();
        Map<UUID, Set<UUID>> down = new HashMap<>();
        for (ServiceDependency d : dependencies.findAll()) {
            up.computeIfAbsent(d.getServiceId(), k -> new HashSet<>()).add(d.getDependsOnId());
            down.computeIfAbsent(d.getDependsOnId(), k -> new HashSet<>()).add(d.getServiceId());
        }
        graph = new Graph(up, down);
    }

    /**
     * Immutable dependency graph. "Upstream" = something a service depends on (a failure there tends to cause
     * symptoms in its dependents, which are "downstream").
     */
    public record Graph(Map<UUID, Set<UUID>> upstream, Map<UUID, Set<UUID>> downstream) {

        public Set<UUID> dependenciesOf(UUID id) {
            return upstream.getOrDefault(id, Set.of());
        }

        public Set<UUID> dependentsOf(UUID id) {
            return downstream.getOrDefault(id, Set.of());
        }

        /** True when {@code candidate} is (transitively) a dependency of {@code service}. */
        public boolean isUpstreamOf(UUID candidate, UUID service) {
            return reachable(service, upstream, 6).contains(candidate);
        }

        /** Services within {@code hops} edges in either direction, including the service itself. */
        public Set<UUID> neighborhood(UUID id, int hops) {
            Set<UUID> out = new HashSet<>(reachable(id, upstream, hops));
            out.addAll(reachable(id, downstream, hops));
            out.add(id);
            return out;
        }

        /**
         * The causal chain through a service: itself, what it (transitively) depends on (possible causes) and what
         * (transitively) depends on it (where symptoms appear). Siblings that merely share a neighbour are excluded.
         */
        public Set<UUID> causalChain(UUID id, int hops) {
            Set<UUID> out = new HashSet<>(reachable(id, upstream, hops));
            out.addAll(reachable(id, downstream, hops));
            out.add(id);
            return out;
        }

        /** Number of services that (transitively) depend on this one: a proxy for blast radius. */
        public int dependentCount(UUID id) {
            return reachable(id, downstream, 6).size();
        }

        /** How many dependency hops lie below this service; deeper = more foundational. */
        public int depth(UUID id) {
            return longest(id, new HashSet<>());
        }

        private int longest(UUID id, Set<UUID> visiting) {
            if (!visiting.add(id)) return 0;
            int best = 0;
            for (UUID dep : dependenciesOf(id)) best = Math.max(best, 1 + longest(dep, visiting));
            visiting.remove(id);
            return best;
        }

        private static Set<UUID> reachable(UUID start, Map<UUID, Set<UUID>> edges, int maxHops) {
            Set<UUID> seen = new HashSet<>();
            Deque<Map.Entry<UUID, Integer>> queue = new ArrayDeque<>();
            queue.add(Map.entry(start, 0));
            while (!queue.isEmpty()) {
                var cur = queue.poll();
                if (cur.getValue() >= maxHops) continue;
                for (UUID next : edges.getOrDefault(cur.getKey(), Set.of())) {
                    if (seen.add(next)) queue.add(Map.entry(next, cur.getValue() + 1));
                }
            }
            seen.remove(start);
            return seen;
        }

        public List<UUID> sortedMostUpstreamFirst(Collection<UUID> ids) {
            return ids.stream().sorted((a, b) -> {
                if (isUpstreamOf(a, b)) return -1;
                if (isUpstreamOf(b, a)) return 1;
                return Integer.compare(dependentCount(b), dependentCount(a));
            }).toList();
        }
    }
}
