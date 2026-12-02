package com.incidentanalyzer.knowledge;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "knowledge_documents")
public class KnowledgeDocument {

    public enum SourceType { RUNBOOK, ARCHITECTURE, POSTMORTEM, TROUBLESHOOTING, OTHER }

    public enum Status { PROCESSING, INDEXED, FAILED }

    @Id
    private UUID id;

    @Column(nullable = false)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false)
    private SourceType sourceType;

    @Column(name = "file_name")
    private String fileName;

    @Column(name = "content_type")
    private String contentType;

    @Column(nullable = false)
    private String checksum;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(nullable = false)
    private int version;

    @Column(name = "chunk_count", nullable = false)
    private int chunkCount;

    private String error;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<String> tags;

    @Column(name = "uploaded_by")
    private String uploadedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected KnowledgeDocument() {}

    public KnowledgeDocument(String title, SourceType sourceType, String fileName, String contentType, String checksum,
                             List<String> tags, String uploadedBy) {
        this.id = UUID.randomUUID();
        this.title = title;
        this.sourceType = sourceType;
        this.fileName = fileName;
        this.contentType = contentType;
        this.checksum = checksum;
        this.status = Status.PROCESSING;
        this.version = 1;
        this.tags = tags;
        this.uploadedBy = uploadedBy;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void newVersion(String fileName, String contentType, String checksum, String uploadedBy) {
        this.fileName = fileName;
        this.contentType = contentType;
        this.checksum = checksum;
        this.uploadedBy = uploadedBy;
        this.version++;
        this.status = Status.PROCESSING;
        this.error = null;
        this.updatedAt = Instant.now();
    }

    public void indexed(int chunks, String warning) {
        this.status = Status.INDEXED;
        this.chunkCount = chunks;
        this.error = warning;
        this.updatedAt = Instant.now();
    }

    public void failed(String error) {
        this.status = Status.FAILED;
        this.error = error;
        this.updatedAt = Instant.now();
    }

    public void clearWarning() {
        this.error = null;
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public String getTitle() { return title; }
    public SourceType getSourceType() { return sourceType; }
    public String getFileName() { return fileName; }
    public String getContentType() { return contentType; }
    public String getChecksum() { return checksum; }
    public Status getStatus() { return status; }
    public int getVersion() { return version; }
    public int getChunkCount() { return chunkCount; }
    public String getError() { return error; }
    public List<String> getTags() { return tags; }
    public String getUploadedBy() { return uploadedBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setSourceType(SourceType sourceType) { this.sourceType = sourceType; }
    public void setTags(List<String> tags) { this.tags = tags; }
}
