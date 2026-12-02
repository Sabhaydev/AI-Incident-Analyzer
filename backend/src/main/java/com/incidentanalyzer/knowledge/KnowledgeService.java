package com.incidentanalyzer.knowledge;

import com.incidentanalyzer.ai.AiServiceClient;
import com.incidentanalyzer.audit.AuditService;
import com.incidentanalyzer.auth.CurrentUser;
import com.incidentanalyzer.common.BadRequestException;
import com.incidentanalyzer.common.NotFoundException;
import com.incidentanalyzer.common.Redactor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.tika.Tika;
import org.apache.tika.exception.TikaException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Ingests operational documents (runbooks, postmortems, architecture notes) and serves hybrid retrieval. */
@Service
public class KnowledgeService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeService.class);
    private static final Set<String> ALLOWED_EXTENSIONS = Set.of("md", "markdown", "txt", "pdf", "docx");
    private static final int MAX_BYTES = 15 * 1024 * 1024;
    private static final int EMBED_BATCH = 64;

    public record UploadResult(KnowledgeDocument document, boolean created, boolean unchanged) {}

    private final KnowledgeDocumentRepository documents;
    private final KnowledgeIndex index;
    private final AiServiceClient ai;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Tika tika = new Tika();
    private final Timer retrievalTimer;
    private volatile String embeddingModel;

    public KnowledgeService(KnowledgeDocumentRepository documents, KnowledgeIndex index, AiServiceClient ai,
                            AuditService audit, TransactionTemplate tx, MeterRegistry meters) {
        this.documents = documents;
        this.index = index;
        this.ai = ai;
        this.audit = audit;
        this.tx = tx;
        this.retrievalTimer = Timer.builder("analyzer.rag.retrieval.latency").register(meters);
    }

    public UploadResult upload(String fileName, String contentType, byte[] bytes, String title,
                               KnowledgeDocument.SourceType sourceType, List<String> tags) {
        if (bytes.length == 0) throw new BadRequestException("Document is empty");
        if (bytes.length > MAX_BYTES) throw new BadRequestException("Document exceeds 15 MB");
        String ext = extension(fileName);
        if (!ALLOWED_EXTENSIONS.contains(ext)) throw new BadRequestException("Supported document types: " + ALLOWED_EXTENSIONS);

        String text = extractText(ext, bytes);
        if (text.isBlank()) throw new BadRequestException("No text could be extracted from the document");
        text = Redactor.redact(text);

        String checksum = sha256(bytes);
        String effectiveTitle = title == null || title.isBlank() ? stripExtension(fileName) : title.trim();
        if (effectiveTitle.length() > 290) effectiveTitle = effectiveTitle.substring(0, 290);

        var sameContent = documents.findFirstByChecksum(checksum);
        if (sameContent.isPresent()) return new UploadResult(sameContent.get(), false, true);

        String user = CurrentUser.email();
        String finalTitle = effectiveTitle;
        // Same title, new content => new version of an existing document (re-index).
        KnowledgeDocument doc = tx.execute(s -> documents.findFirstByTitleIgnoreCase(finalTitle).map(existing -> {
            existing.newVersion(fileName, contentType, checksum, user);
            if (sourceType != null) existing.setSourceType(sourceType);
            if (tags != null && !tags.isEmpty()) existing.setTags(tags);
            return documents.save(existing);
        }).orElseGet(() -> documents.save(new KnowledgeDocument(finalTitle,
                sourceType == null ? KnowledgeDocument.SourceType.OTHER : sourceType, fileName, contentType, checksum, tags, user))));
        boolean created = doc.getVersion() == 1;

        index(doc, text);
        audit.record(created ? "KNOWLEDGE_DOCUMENT_UPLOADED" : "KNOWLEDGE_DOCUMENT_REINDEXED", "KnowledgeDocument",
                doc.getId().toString(), Map.of("title", doc.getTitle(), "version", doc.getVersion(), "chunks", doc.getChunkCount()));
        return new UploadResult(documents.findById(doc.getId()).orElse(doc), created, false);
    }

    /** Chunks, embeds (when the AI service is available) and stores a document's text. */
    public void index(KnowledgeDocument doc, String text) {
        try {
            List<String> chunks = Chunker.chunk(doc.getTitle(), text);
            List<float[]> embeddings = null;
            String warning = null;
            try {
                embeddings = embedAll(chunks);
            } catch (RuntimeException e) {
                warning = "Embeddings unavailable (" + e.getClass().getSimpleName() + "); keyword retrieval only until re-embedded";
                log.warn("Embedding failed for document {}: {}", doc.getTitle(), e.getMessage());
            }
            List<float[]> finalEmbeddings = embeddings;
            String warn = warning;
            tx.executeWithoutResult(s -> {
                index.replaceDocumentChunks(doc.getId(), doc.getTitle(), chunks, finalEmbeddings, embeddingModel);
                KnowledgeDocument d = documents.findById(doc.getId()).orElseThrow();
                d.indexed(chunks.size(), warn);
            });
        } catch (RuntimeException e) {
            tx.executeWithoutResult(s -> documents.findById(doc.getId()).ifPresent(d -> d.failed(e.getMessage())));
            throw e;
        }
    }

    private List<float[]> embedAll(List<String> texts) {
        List<float[]> out = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i += EMBED_BATCH) {
            var resp = ai.embed(texts.subList(i, Math.min(texts.size(), i + EMBED_BATCH)));
            if (resp == null || resp.embeddings() == null) throw new IllegalStateException("Empty embedding response");
            embeddingModel = resp.model();
            out.addAll(resp.embeddings());
        }
        return out;
    }

    /** Back-fills embeddings for chunks indexed while the AI service was unavailable. */
    @Scheduled(fixedDelay = 120_000, initialDelay = 30_000)
    public void backfillEmbeddings() {
        List<KnowledgeIndex.Chunk> pending = index.chunksWithoutEmbedding(EMBED_BATCH);
        if (pending.isEmpty() || ai.health() == null) return;
        try {
            List<float[]> emb = embedAll(pending.stream().map(KnowledgeIndex.Chunk::content).toList());
            Map<UUID, float[]> updates = new LinkedHashMap<>();
            for (int i = 0; i < pending.size(); i++) updates.put(pending.get(i).id(), emb.get(i));
            index.updateEmbeddings(updates, embeddingModel);
            pending.stream().map(KnowledgeIndex.Chunk::documentId).distinct().forEach(docId ->
                    tx.executeWithoutResult(s -> documents.findById(docId).ifPresent(d -> {
                        if (index.chunksOf(docId).stream().allMatch(c -> c.embedding() != null)) d.clearWarning();
                    })));
            log.info("Back-filled embeddings for {} knowledge chunks", updates.size());
        } catch (RuntimeException e) {
            log.debug("Embedding back-fill skipped: {}", e.getMessage());
        }
    }

    public List<KnowledgeIndex.Hit> search(String query, int topK) {
        if (query == null || query.isBlank()) return List.of();
        return retrievalTimer.record(() -> {
            float[] q = null;
            if (index.embeddedCount() > 0) {
                try {
                    var resp = ai.embed(List.of(query.length() > 4000 ? query.substring(0, 4000) : query));
                    if (resp != null && resp.embeddings() != null && !resp.embeddings().isEmpty()) {
                        q = resp.embeddings().getFirst();
                        embeddingModel = resp.model();
                    }
                } catch (RuntimeException e) {
                    log.debug("Query embedding unavailable, keyword retrieval only: {}", e.getMessage());
                }
            }
            return index.search(query, q, embeddingModel, Math.min(Math.max(topK, 1), 20));
        });
    }

    public void delete(UUID id) {
        KnowledgeDocument doc = documents.findById(id).orElseThrow(() -> new NotFoundException("Knowledge document", id));
        tx.executeWithoutResult(s -> documents.deleteById(id));
        index.deleteDocument(id);
        audit.record("KNOWLEDGE_DOCUMENT_DELETED", "KnowledgeDocument", id.toString(), Map.of("title", doc.getTitle()));
    }

    // ------------------------------------------------------------------ helpers

    private String extractText(String ext, byte[] bytes) {
        if (ext.equals("md") || ext.equals("markdown") || ext.equals("txt")) return new String(bytes, StandardCharsets.UTF_8);
        try {
            tika.setMaxStringLength(5_000_000);
            return tika.parseToString(new ByteArrayInputStream(bytes));
        } catch (IOException | TikaException e) {
            throw new BadRequestException("Could not extract text from document: " + e.getMessage());
        }
    }

    private static String extension(String fileName) {
        if (fileName == null) return "";
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String stripExtension(String fileName) {
        if (fileName == null) return "Untitled";
        int dot = fileName.lastIndexOf('.');
        String base = dot < 0 ? fileName : fileName.substring(0, dot);
        return base.replace('_', ' ').replace('-', ' ').trim();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<KnowledgeIndex.Chunk> chunksOf(UUID documentId) {
        return index.chunksOf(documentId);
    }

    public String embeddingModel() {
        return embeddingModel;
    }
}
