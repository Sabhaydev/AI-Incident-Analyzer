package com.incidentanalyzer.knowledge;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, UUID> {

    Optional<KnowledgeDocument> findFirstByChecksum(String checksum);

    Optional<KnowledgeDocument> findFirstByTitleIgnoreCase(String title);

    List<KnowledgeDocument> findAllByOrderByUpdatedAtDesc();
}
