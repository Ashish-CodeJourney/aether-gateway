-- Atomic check-and-add for the concurrency cap. Every slot has a deadline
-- of its own, so one that is never freed (its gateway was killed) stops
-- counting then, however busy the key is. The time is Redis's, the same
-- for every gateway.
--
-- KEYS[1] = q:slots:{q:conc:{keyId}}  (sorted set: requestId by deadline, epoch millis)
-- KEYS[2] = q:conc:{keyId}            (plain set of gateways up to 1.6: only counted, so that both
--                                      kinds can run side by side during an upgrade. It expires five
--                                      minutes after the last of them admitted a request)
-- ARGV[1] = cap
-- ARGV[2] = requestId
-- ARGV[3] = lease_millis
--
-- Returns 1 if acquired (also when this request already has a slot), 0 if the cap is reached.

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local lease = tonumber(ARGV[3])

redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now)

if not redis.call('ZSCORE', KEYS[1], ARGV[2])
        and redis.call('ZCARD', KEYS[1]) + redis.call('SCARD', KEYS[2]) >= tonumber(ARGV[1]) then
    return 0
end

redis.call('ZADD', KEYS[1], now + lease, ARGV[2])
if redis.call('PTTL', KEYS[1]) < lease then
    redis.call('PEXPIRE', KEYS[1], lease)
end
return 1
