-- Frees the slot of a request that has ended, and those whose deadline has passed.
--
-- KEYS[1] = q:slots:{q:conc:{keyId}}
-- ARGV[1] = requestId
--
-- Returns 1 if the request had a slot, 0 if not.

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

local freed = redis.call('ZREM', KEYS[1], ARGV[1])
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)
return freed
