package com.incidentanalyzer;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the PostgreSQL migrations against real PostgreSQL + pgvector (Testcontainers). Tagged "docker":
 * excluded from the default build, run in CI with {@code mvn verify -Pci}.
 */
@Tag("docker")
@Testcontainers
@ActiveProfiles("docker")
@SpringBootTest(properties = {
        "app.kafka.enabled=false", "app.redis.enabled=false", "app.demo.background-traffic=false",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "app.ai.service-url=http://127.0.0.1:9",
})
class PostgresMigrationIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired JdbcTemplate jdbc;

    @Test
    void migrationsCreateSchemaWithPgvector() {
        assertThat(jdbc.queryForObject("select count(*) from pg_extension where extname = 'vector'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from users", Integer.class)).isGreaterThan(0);
        assertThat(jdbc.queryForObject("select count(*) from knowledge_chunks", Integer.class)).isGreaterThan(0);
        // vector distance operator works on stored embeddings column type
        assertThat(jdbc.queryForObject("select '[1,0]'::vector <=> '[1,0]'::vector", Double.class)).isZero();
    }
}
