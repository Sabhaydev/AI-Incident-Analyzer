package com.incidentanalyzer.knowledge;

import com.incidentanalyzer.common.NotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {

    public record DocumentDto(UUID id, String title, KnowledgeDocument.SourceType sourceType, String fileName,
                              KnowledgeDocument.Status status, int version, int chunkCount, String warning,
                              List<String> tags, String uploadedBy, Instant createdAt, Instant updatedAt, long embeddedChunks) {}

    public record ChunkDto(UUID id, String content, boolean embedded) {}

    public record DocumentDetail(DocumentDto document, List<ChunkDto> chunks) {}

    public record SearchHit(UUID chunkId, UUID documentId, String title, String content, double score,
                            double vectorScore, double keywordScore) {}

    public record UploadResponse(DocumentDto document, boolean created, boolean unchanged) {}

    private final KnowledgeService service;
    private final KnowledgeDocumentRepository documents;
    private final KnowledgeIndex index;

    public KnowledgeController(KnowledgeService service, KnowledgeDocumentRepository documents, KnowledgeIndex index) {
        this.service = service;
        this.documents = documents;
        this.index = index;
    }

    @GetMapping("/documents")
    public List<DocumentDto> list() {
        return documents.findAllByOrderByUpdatedAtDesc().stream().map(this::toDto).toList();
    }

    @GetMapping("/documents/{id}")
    public DocumentDetail get(@PathVariable UUID id) {
        KnowledgeDocument d = documents.findById(id).orElseThrow(() -> new NotFoundException("Knowledge document", id));
        List<ChunkDto> chunks = index.chunksOf(id).stream()
                .map(c -> new ChunkDto(c.id(), c.content(), c.embedding() != null)).toList();
        return new DocumentDetail(toDto(d), chunks);
    }

    @PostMapping(value = "/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UploadResponse> upload(@RequestParam("file") MultipartFile file,
                                                 @RequestParam(value = "title", required = false) String title,
                                                 @RequestParam(value = "sourceType", required = false) KnowledgeDocument.SourceType sourceType,
                                                 @RequestParam(value = "tags", required = false) String tags) throws IOException {
        List<String> tagList = tags == null || tags.isBlank() ? List.of()
                : Arrays.stream(tags.split(",")).map(String::trim).filter(t -> !t.isEmpty()).limit(10).toList();
        var result = service.upload(file.getOriginalFilename(), file.getContentType(), file.getBytes(), title, sourceType, tagList);
        return ResponseEntity.status(result.unchanged() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(new UploadResponse(toDto(result.document()), result.created(), result.unchanged()));
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        service.delete(id);
    }

    @GetMapping("/search")
    public List<SearchHit> search(@RequestParam("q") String q, @RequestParam(defaultValue = "5") int topK) {
        return service.search(q, topK).stream().map(h -> new SearchHit(h.chunk().id(), h.chunk().documentId(), h.chunk().title(),
                h.chunk().content(), h.score(), round(h.vectorScore()), round(h.keywordScore()))).toList();
    }

    private DocumentDto toDto(KnowledgeDocument d) {
        long embedded = index.chunksOf(d.getId()).stream().filter(c -> c.embedding() != null).count();
        return new DocumentDto(d.getId(), d.getTitle(), d.getSourceType(), d.getFileName(), d.getStatus(), d.getVersion(),
                d.getChunkCount(), d.getError(), d.getTags(), d.getUploadedBy(), d.getCreatedAt(), d.getUpdatedAt(), embedded);
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
