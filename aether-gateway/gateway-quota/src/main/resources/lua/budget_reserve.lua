-- Atomically checks the monthly token budget and, if there is room,
-- counts a pessimistic estimate against it before dispatch, so that
-- concurrent requests cannot collectively overshoot the budget between
-- check and reserve. Safe to run again for the same request: the client
-- sends a command twice when a connection breaks before its answer, and
-- it may arrive only after the caller has given it up.
--
-- The three keys are in one hash slot: the last two carry the first one's
-- name as their hash tag.
--
-- KEYS[1] = q:tokens:{keyId}:{yyyyMM}        (monthly counter, includes reservations)
-- KEYS[2] = q:reserved:{KEYS[1]}:{requestId} (the estimate counted for this request, until it is settled)
-- KEYS[3] = q:settled:{KEYS[1]}:{requestId}  (exists once this request was settled or given up)
-- ARGV[1] = monthly_budget
-- ARGV[2] = estimated_tokens
-- ARGV[3] = counter_ttl_seconds  (also the reservation's: it is gone no sooner than what it is counted in)
--
-- Returns {1, new_total} if reserved, {0, current_total} if rejected.

local budget = tonumber(ARGV[1])
local estimate = tonumber(ARGV[2])
local ttl = tonumber(ARGV[3])

local current = tonumber(redis.call('GET', KEYS[1]) or '0')

if redis.call('EXISTS', KEYS[3]) == 1 then
    return {0, current}
end
if redis.call('EXISTS', KEYS[2]) == 1 then
    return {1, current}
end
if current + estimate > budget then
    return {0, current}
end

local new_total = redis.call('INCRBY', KEYS[1], estimate)
redis.call('EXPIRE', KEYS[1], ttl)
redis.call('SET', KEYS[2], estimate, 'EX', ttl)

return {1, new_total}
