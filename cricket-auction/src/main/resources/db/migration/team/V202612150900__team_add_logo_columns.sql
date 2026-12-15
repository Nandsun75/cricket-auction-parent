-- FEAT-014 (EPIC-001 rev4..rev6, ADR-0008, ADR-0017):
-- optional team logo stored in media BlobStorage; null when absent.

ALTER TABLE team_team
  ADD COLUMN logo_key          text NULL,
  ADD COLUMN logo_content_type text NULL CHECK (logo_content_type IS NULL OR logo_content_type IN ('image/jpeg', 'image/png')),
  ADD CONSTRAINT team_logo_consistent CHECK ((logo_key IS NULL) = (logo_content_type IS NULL));
