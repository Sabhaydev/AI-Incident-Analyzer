package com.incidentanalyzer.knowledge;

import com.incidentanalyzer.common.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Storage and retrieval of knowledge chunks. Vector similarity uses pgvector in PostgreSQL ({@code app.vector-store=pgvector})
 * or an in-memory cosine scan for the embedded profile; keyword relevance is computed over an in-memory copy of the
 * chunks so retrieval still works (degraded) when embeddings are unavailable.
 */
@Component
public class KnowledgeIndex {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeIndex.class);
    private static final Set<String> STOPWORDS = Set.of("the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "is",
            "are", "was", "were", "be", "with", "at", "by", "from", "this", "that", "it", "as", "not", "no", "if", "then");

    public record Chunk(UUID id, UUID documentId, String title, int chunkIndex, String content, float[] embedding, String embeddingModel) {}

    public record Hit(Chunk chunk, double score, double vectorScore, double keywordScore) {}

    private final JdbcTemplate jdbc;
    private final boolean pgvector;
    private final Map<UUID, Chunk> cache = new ConcurrentHashMap<>();

    public KnowledgeIndex(JdbcTemplate jdbc, AppProperties props) {
        this.jdbc = jdbc;
        this.pgvector = "pgvector".equalsIgnoreCase(props.vectorStore());
    }

    @EventListener(ApplicationReadyEvent.class)
    public void load() {
        cache.clear();
        jdbc.query("""
                select c.id, c.document_id, d.title, c.chunk_index, c.content, cast(c.embedding as varchar) as emb, c.embedding_model
                from knowledge_chunks c join knowledge_documents d on d.id = c.document_id
                where d.status = 'INDEXED'
                """, rs -> {
            UUID id = rs.getObject("id", UUID.class);
            cache.put(id, new Chunk(id, rs.getObject("document_id", UUID.class), rs.getString("title"), rs.getInt("chunk_index"),
                    rs.getString("content"), parseVector(rs.getString("emb")), rs.getString("embedding_model")));
        });
        log.info("Knowledge index loaded {} chunks ({} mode)", cache.size(), pgvector ? "pgvector" : "in-memory");
    }

    public void replaceDocumentChunks(UUID documentId, String title, List<String> contents, List<float[]> embeddings, String model) {
        jdbc.update("delete from knowledge_chunks where document_id = ?", documentId);
        cache.values().removeIf(c -> c.documentId().equals(documentId));
        Timestamp now = Timestamp.from(Instant.now());
        for (int i = 0; i < contents.size(); i++) {
            UUID id = UUID.randomUUID();
            float[] emb = embeddings == null ? null : embeddings.get(i);
            jdbc.update("insert into knowledge_chunks (id, document_id, chunk_index, content, embedding, embedding_model, created_at) values (?, ?, ?, ?, "
                            + (pgvector ? "cast(? as vector)" : "?") + ", ?, ?)",
                    id, documentId, i, contents.get(i), formatVector(emb), emb == null ? null : model, now);
            cache.put(id, new Chunk(id, documentId, title, i, contents.get(i), emb, emb == null ? null : model));
        }
    }

    public void updateEmbeddings(Map<UUID, float[]> embeddings, String model) {
        embeddings.forEach((id, emb) -> {
            jdbc.update("update knowledge_chunks set embedding = " + (pgvector ? "cast(? as vector)" : "?") + ", embedding_model = ? where id = ?",
                    formatVector(emb), model, id);
            cache.computeIfPresent(id, (k, c) -> new Chunk(c.id(), c.documentId(), c.title(), c.chunkIndex(), c.content(), emb, model));
        });
    }

    public void deleteDocument(UUID documentId) {
        cache.values().removeIf(c -> c.documentId().equals(documentId));
    }

    public void renameDocument(UUID documentId, String title) {
        cache.replaceAll((k, c) -> c.documentId().equals(documentId)
                ? new Chunk(c.id(), c.documentId(), title, c.chunkIndex(), c.content(), c.embedding(), c.embeddingModel()) : c);
    }

    public List<Chunk> chunksWithoutEmbedding(int limit) {
        return cache.values().stream().filter(c -> c.embedding() == null).limit(limit).toList();
    }

    public List<Chunk> chunksOf(UUID documentId) {
        return cache.values().stream().filter(c -> c.documentId().equals(documentId))
                .sorted(Comparator.comparingInt(Chunk::chunkIndex)).toList();
    }

    public int size() {
        return cache.size();
    }

    public long embeddedCount() {
        return cache.values().stream().filter(c -> c.embedding() != null).count();
    }

    // ------------------------------------------------------------------ retrieval

    /** Hybrid retrieval: 0.7 × vector similarity + 0.3 × keyword relevance (either part may be absent). */
    public List<Hit> search(String query, float[] queryEmbedding, String model, int topK) {
        Map<UUID, Double> vector = queryEmbedding == null ? Map.of() : vectorScores(queryEmbedding, model, topK * 4);
        Map<UUID, Double> keyword = keywordScores(query, topK * 4);
        Set<UUID> ids = new HashSet<>(vector.keySet());
        ids.addAll(keyword.keySet());
        boolean hasVector = !vector.isEmpty();
        List<Hit> hits = new ArrayList<>();
        for (UUID id : ids) {
            Chunk c = cache.get(id);
            if (c == null) continue;
            double v = vector.getOrDefault(id, 0.0);
            double k = keyword.getOrDefault(id, 0.0);
            double score = hasVector ? 0.7 * v + 0.3 * k : k;
            if (score > 0.05) hits.add(new Hit(c, Math.round(score * 1000) / 1000.0, v, k));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        // Diversity: at most two chunks per document.
        Map<UUID, Integer> perDoc = new HashMap<>();
        return hits.stream().filter(h -> perDoc.merge(h.chunk().documentId(), 1, Integer::sum) <= 2).limit(topK).toList();
    }

    private Map<UUID, Double> vectorScores(float[] q, String model, int limit) {
        if (pgvector) {
            try {
                Map<UUID, Double> out = new LinkedHashMap<>();
                String vec = formatVector(q);
                jdbc.query("""
                        select c.id, 1 - (c.embedding <=> cast(? as vector)) as score
                        from knowledge_chunks c join knowledge_documents d on d.id = c.document_id
                        where c.embedding is not null and c.embedding_model = ? and d.status = 'INDEXED'
                        order by c.embedding <=> cast(? as vector) limit ?
                        """, rs -> { out.put(rs.getObject("id", UUID.class), Math.max(0, rs.getDouble("score"))); },
                        vec, model, vec, limit);
                return out;
            } catch (RuntimeException e) {
                log.warn("pgvector search failed, falling back to in-memory scan: {}", e.getMessage());
            }
        }
        return cache.values().stream()
                .filter(c -> c.embedding() != null && c.embedding().length == q.length && (model == null || model.equals(c.embeddingModel())))
                .collect(Collectors.toMap(Chunk::id, c -> Math.max(0, cosine(q, c.embedding()))))
                .entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).limit(limit)
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, LinkedHashMap::new));
    }

    /** BM25-style keyword relevance, normalised to 0..1 against the best match. */
    private Map<UUID, Double> keywordScores(String query, int limit) {
        List<String> terms = tokenize(query).stream().distinct().toList();
        if (terms.isEmpty() || cache.isEmpty()) return Map.of();
        Collection<Chunk> chunks = cache.values();
        int n = chunks.size();
        double avgLen = chunks.stream().mapToInt(c -> c.content().length()).average().orElse(1) / 6.0;
        Map<String, Long> df = new HashMap<>();
        Map<UUID, List<String>> tokensByChunk = new HashMap<>();
        for (Chunk c : chunks) {
            List<String> toks = tokenize(c.title() + " " + c.content());
            tokensByChunk.put(c.id(), toks);
            new HashSet<>(toks).forEach(t -> { if (terms.contains(t)) df.merge(t, 1L, Long::sum); });
        }
        Map<UUID, Double> raw = new HashMap<>();
        for (Chunk c : chunks) {
            List<String> toks = tokensByChunk.get(c.id());
            Map<String, Long> tf = toks.stream().filter(terms::contains).collect(Collectors.groupingBy(t -> t, Collectors.counting()));
            double s = 0;
            for (var e : tf.entrySet()) {
                double idf = Math.log(1 + (n - df.getOrDefault(e.getKey(), 0L) + 0.5) / (df.getOrDefault(e.getKey(), 0L) + 0.5));
                double f = e.getValue();
                s += idf * (f * 2.2) / (f + 1.2 * (0.25 + 0.75 * toks.size() / avgLen));
            }
            if (s > 0) raw.put(c.id(), s);
        }
        double max = raw.values().stream().mapToDouble(Double::doubleValue).max().orElse(1);
        return raw.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).limit(limit)
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue() / max, (a, b) -> a, LinkedHashMap::new));
    }

    static List<String> tokenize(String text) {
        if (text == null) return List.of();
        return Arrays.stream(text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+"))
                .filter(t -> t.length() > 2 && !STOPWORDS.contains(t))
                .toList();
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    static String formatVector(float[] v) {
        if (v == null) return null;
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(v[i]);
        }
        return sb.append(']').toString();
    }

    static float[] parseVector(String s) {
        if (s == null || s.isBlank()) return null;
        String body = s.trim();
        if (body.startsWith("[")) body = body.substring(1, body.length() - 1);
        if (body.isBlank()) return null;
        String[] parts = body.split(",");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i].trim());
        return out;
    }
}
