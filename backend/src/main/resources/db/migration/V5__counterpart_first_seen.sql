-- When a document first turned up in Counterpart; analysed_at changes with every new analysis.
ALTER TABLE counterpart_document ADD COLUMN first_seen_at TIMESTAMP(6) WITH TIME ZONE;
UPDATE counterpart_document SET first_seen_at = analysed_at;
ALTER TABLE counterpart_document ALTER COLUMN first_seen_at SET NOT NULL;
