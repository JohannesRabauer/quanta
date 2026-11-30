-- Baseline of the Quanta schema (formerly created by Hibernate's schema-management=update).
--
-- Existing installations already contain these tables; they are adopted via Flyway's baseline-on-migrate
-- (baseline version 1, see application.properties), so this script only runs on a fresh database.
--
-- NOT part of this script:
--   * CREATE EXTENSION vector: done by db/init/01-enable-pgvector.sql (compose) / the pgvector store.
--   * embedding_chunks (vector store): created by quarkus-langchain4j-pgvector (create-table=true) because its
--     vector dimension depends on the embedding provider (1024 Ollama, 1536 OpenAI). See agent.md.

-- One row per source file: result of the extraction stage.
CREATE TABLE extraction (
    source_path          VARCHAR(2048) NOT NULL,
    content_sha256       VARCHAR(64),
    error                TEXT,
    extracted_at         TIMESTAMP(6) WITH TIME ZONE,
    method               VARCHAR(32),
    model                VARCHAR(128),
    output_path          VARCHAR(2048),
    page_count           INTEGER,
    relative_path        VARCHAR(2048),
    source_last_modified BIGINT,
    status               VARCHAR(16)   NOT NULL,
    text                 TEXT,
    written_sha256       VARCHAR(64),
    text_sha256          VARCHAR(64),
    CONSTRAINT extraction_pkey PRIMARY KEY (source_path),
    CONSTRAINT extraction_status_check
        CHECK (status IN ('DONE', 'FAILED', 'UNSUPPORTED', 'SKIPPED', 'CONFLICT'))
);

-- Full-text index over the extracted text (German + English); queries must use exactly this expression.
-- [jooq ignore start]
CREATE INDEX extraction_text_fts ON extraction USING gin
    ((to_tsvector('german', coalesce(text, '')) || to_tsvector('english', coalesce(text, ''))));
-- [jooq ignore stop]

-- Summary, tags and relations per indexed file.
CREATE TABLE file_metadata (
    path                VARCHAR(1024) NOT NULL,
    content_sha256      VARCHAR(64),
    last_modified       BIGINT,
    relations           TEXT,
    summary             TEXT,
    tags                TEXT,
    indexed_text_sha256 VARCHAR(64),
    index_version       INTEGER,
    CONSTRAINT file_metadata_pkey PRIMARY KEY (path)
);
