-- Catch-up for installations that were adopted by baseline-on-migrate (V1 is skipped for them) but were last run
-- with an older Quanta version whose Hibernate auto-update had not yet added these columns / the full-text index.
-- A no-op on every database that is already up to date, including fresh ones (V1 creates all of this).
ALTER TABLE extraction ADD COLUMN IF NOT EXISTS source_last_modified BIGINT;
ALTER TABLE extraction ADD COLUMN IF NOT EXISTS written_sha256 VARCHAR(64);
ALTER TABLE extraction ADD COLUMN IF NOT EXISTS text_sha256 VARCHAR(64);
ALTER TABLE file_metadata ADD COLUMN IF NOT EXISTS content_sha256 VARCHAR(64);
ALTER TABLE file_metadata ADD COLUMN IF NOT EXISTS indexed_text_sha256 VARCHAR(64);
ALTER TABLE file_metadata ADD COLUMN IF NOT EXISTS index_version INTEGER;

-- [jooq ignore start]
CREATE INDEX IF NOT EXISTS extraction_text_fts ON extraction USING gin
    ((to_tsvector('german', coalesce(text, '')) || to_tsvector('english', coalesce(text, ''))));
-- [jooq ignore stop]
