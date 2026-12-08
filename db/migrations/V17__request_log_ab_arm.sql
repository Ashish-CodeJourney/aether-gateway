-- A/B traffic splitting: the name of the arm that served the request on
-- an A/B route. NULL for requests to a route without an A/B split.
ALTER TABLE request_log ADD COLUMN ab_arm TEXT;
