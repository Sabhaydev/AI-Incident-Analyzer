package com.incidentanalyzer.demo;

import com.incidentanalyzer.common.AppProperties;
import com.incidentanalyzer.knowledge.KnowledgeDocument;
import com.incidentanalyzer.knowledge.KnowledgeDocumentRepository;
import com.incidentanalyzer.knowledge.KnowledgeService;
import com.incidentanalyzer.services.MonitoredService;
import com.incidentanalyzer.services.MonitoredServiceRepository;
import com.incidentanalyzer.services.ServiceDependency;
import com.incidentanalyzer.services.ServiceDependencyRepository;
import com.incidentanalyzer.users.User;
import com.incidentanalyzer.users.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Creates demo users, a realistic service topology and a starter knowledge base on first start.
 * Disabled with {@code SEED_DEMO_DATA=false}; never overwrites existing data.
 */
@Component
@Order(1)
public class DataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);
    static final String ENV = "prod";

    private record Svc(String name, MonitoredService.Criticality criticality, String team, String description) {}

    static final List<String[]> DEPENDENCIES = List.of(
            new String[]{"web-frontend", "api-gateway"},
            new String[]{"api-gateway", "auth-service"},
            new String[]{"api-gateway", "order-service"},
            new String[]{"api-gateway", "catalog-service"},
            new String[]{"order-service", "payment-service"},
            new String[]{"order-service", "inventory-service"},
            new String[]{"order-service", "notification-service"},
            new String[]{"payment-service", "payments-db"},
            new String[]{"payment-service", "fraud-service"},
            new String[]{"inventory-service", "redis-cache"},
            new String[]{"auth-service", "redis-cache"},
            new String[]{"catalog-service", "redis-cache"});

    private static final List<Svc> SERVICES = List.of(
            new Svc("web-frontend", MonitoredService.Criticality.HIGH, "web-platform", "Customer-facing web application"),
            new Svc("api-gateway", MonitoredService.Criticality.CRITICAL, "platform", "Edge gateway: routing, auth, rate limiting"),
            new Svc("auth-service", MonitoredService.Criticality.HIGH, "identity", "Login, sessions and token issuance"),
            new Svc("order-service", MonitoredService.Criticality.HIGH, "commerce", "Order placement and orchestration"),
            new Svc("payment-service", MonitoredService.Criticality.CRITICAL, "payments", "Card authorisation and capture"),
            new Svc("payments-db", MonitoredService.Criticality.CRITICAL, "payments", "PostgreSQL cluster for payments (via PgBouncer)"),
            new Svc("fraud-service", MonitoredService.Criticality.MEDIUM, "risk", "Real-time fraud scoring"),
            new Svc("inventory-service", MonitoredService.Criticality.MEDIUM, "commerce", "Stock levels and reservations"),
            new Svc("catalog-service", MonitoredService.Criticality.MEDIUM, "commerce", "Product catalogue and search"),
            new Svc("notification-service", MonitoredService.Criticality.LOW, "engagement", "Email/SMS notifications"),
            new Svc("redis-cache", MonitoredService.Criticality.HIGH, "platform", "Shared Redis cache"));

    private final AppProperties props;
    private final UserRepository users;
    private final MonitoredServiceRepository services;
    private final ServiceDependencyRepository dependencies;
    private final KnowledgeDocumentRepository documents;
    private final KnowledgeService knowledge;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate tx;

    public DataSeeder(AppProperties props, UserRepository users, MonitoredServiceRepository services,
                      ServiceDependencyRepository dependencies, KnowledgeDocumentRepository documents,
                      KnowledgeService knowledge, PasswordEncoder passwordEncoder, TransactionTemplate tx) {
        this.props = props;
        this.users = users;
        this.services = services;
        this.dependencies = dependencies;
        this.documents = documents;
        this.knowledge = knowledge;
        this.passwordEncoder = passwordEncoder;
        this.tx = tx;
    }

    @Override
    public void run(String... args) {
        if (!props.seed().enabled()) return;
        tx.executeWithoutResult(s -> {
            seedUser("admin@incident-analyzer.dev", "Alex Admin", props.seed().adminPassword(), User.Role.ADMIN);
            seedUser("engineer@incident-analyzer.dev", "Sam Engineer", props.seed().engineerPassword(), User.Role.ENGINEER);
            seedUser("oncall@incident-analyzer.dev", "Riley On-call", props.seed().engineerPassword(), User.Role.ENGINEER);
            seedUser("viewer@incident-analyzer.dev", "Jordan Viewer", props.seed().viewerPassword(), User.Role.VIEWER);
            seedServices();
        });
        seedKnowledge();
    }

    private void seedUser(String email, String name, String password, User.Role role) {
        if (users.existsByEmailIgnoreCase(email)) return;
        users.save(new User(email, name, passwordEncoder.encode(password), role));
        log.info("Seeded demo user {} ({})", email, role);
    }

    private void seedServices() {
        if (services.count() > 0) return;
        Map<String, UUID> ids = new HashMap<>();
        for (Svc s : SERVICES) {
            MonitoredService svc = new MonitoredService(s.name(), ENV, s.criticality());
            svc.setOwnerTeam(s.team());
            svc.setDescription(s.description());
            services.save(svc);
            ids.put(s.name(), svc.getId());
        }
        for (String[] d : DEPENDENCIES) dependencies.save(new ServiceDependency(ids.get(d[0]), ids.get(d[1])));
        log.info("Seeded {} services and {} dependencies", SERVICES.size(), DEPENDENCIES.size());
    }

    private void seedKnowledge() {
        if (documents.count() > 0) return;
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath:knowledge/*.md");
            for (Resource r : resources) {
                String file = r.getFilename();
                byte[] bytes = r.getInputStream().readAllBytes();
                String content = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
                String title = content.lines().filter(l -> l.startsWith("# ")).findFirst().map(l -> l.substring(2).trim()).orElse(file);
                KnowledgeDocument.SourceType type = file == null ? KnowledgeDocument.SourceType.OTHER
                        : file.startsWith("postmortem") ? KnowledgeDocument.SourceType.POSTMORTEM
                        : file.startsWith("architecture") ? KnowledgeDocument.SourceType.ARCHITECTURE
                        : file.startsWith("troubleshooting") ? KnowledgeDocument.SourceType.TROUBLESHOOTING
                        : KnowledgeDocument.SourceType.RUNBOOK;
                knowledge.upload(file, "text/markdown", bytes, title, type, List.of("seed"));
            }
            log.info("Seeded {} knowledge documents", resources.length);
        } catch (IOException | RuntimeException e) {
            log.warn("Knowledge seeding failed: {}", e.getMessage());
        }
    }
}
