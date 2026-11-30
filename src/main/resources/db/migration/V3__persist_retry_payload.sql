-- Existing rows intentionally remain non-replayable: summaries cannot reconstruct a request.
ALTER TABLE communication_attempts ADD COLUMN IF NOT EXISTS retry_payload TEXT;
