-- Cost-aware tiered routing: which tier (cheap or strong) served the
-- request, and which tier the classifier chose. They differ in shadow
-- mode and when a client forced a tier. Both are NULL for requests to a
-- route that is not tiered.
ALTER TABLE request_log ADD COLUMN tier TEXT;
ALTER TABLE request_log ADD COLUMN tier_classified TEXT;
