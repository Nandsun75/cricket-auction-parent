-- Baseline migration. Creates no tables: each module adds its own migrations under
-- db/migration/<module>/ using timestamp versions, for example
--   db/migration/auction/V20261211093000__auction_create_auction_table.sql
-- Table names are prefixed with the owning module (auction_*, team_*, player_*, ...).
SELECT 1;
