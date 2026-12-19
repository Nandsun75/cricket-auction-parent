-- FEAT-030 (EPIC-004, ADR-0026): a register or login request made with a guest token remembers the guest, so the
-- verify can keep the guest's auctions even when the verify itself carries no token. Additive and nullable;
-- the guest may be deleted (merge or clean-up), which clears the reference.

ALTER TABLE auth_otp_request
  ADD COLUMN guest_user_id bigint NULL REFERENCES auth_user (id) ON DELETE SET NULL;

-- Deleting a guest clears its references without scanning the table.
CREATE INDEX auth_otp_request_guest_idx ON auth_otp_request (guest_user_id) WHERE guest_user_id IS NOT NULL;
