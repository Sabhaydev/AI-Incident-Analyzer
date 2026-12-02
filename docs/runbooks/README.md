# Runbooks

The runbooks, postmortem and architecture notes that seed the knowledge base live in
[`backend/src/main/resources/knowledge`](../../backend/src/main/resources/knowledge). They are indexed on first
start (when `SEED_DEMO_DATA=true`) and used for retrieval-augmented analysis.

To add your own, use **Knowledge → Add document** in the UI or `POST /api/v1/knowledge/documents`
(multipart: `file`, optional `title`, `sourceType`, `tags`). Markdown, text, PDF and DOCX are supported.
Uploading a document with an existing title publishes a new version and re-indexes it.

Runbooks retrieve best when they have `## Symptoms`, `## Diagnosis` and `## Mitigation` sections. The analysis
pipeline pulls a matching runbook's Diagnosis/Mitigation sections alongside the best-matching symptom passage,
and recommendations from Mitigation steps are flagged for approval.
