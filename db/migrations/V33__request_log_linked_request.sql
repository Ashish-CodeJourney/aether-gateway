-- Issue #111: a cache judge's own call is logged as a separate entry that names
-- the request it judged. NULL for every other entry. No foreign key: the judge's
-- entry is written before the request it judged.
ALTER TABLE request_log ADD COLUMN linked_request_id UUID;
