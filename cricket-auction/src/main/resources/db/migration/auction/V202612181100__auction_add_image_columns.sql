-- FEAT-025 (EPIC-004): optional auction image (banner or tournament logo), stored through the media module.
-- Both columns are NULL while the auction has no image.

ALTER TABLE auction_auction
  ADD COLUMN image_key varchar(255) NULL,
  ADD COLUMN image_content_type varchar(100) NULL;
