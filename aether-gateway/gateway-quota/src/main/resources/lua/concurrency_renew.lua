-- Moves the deadline of the slot of a request that is still running. A
-- slot that was freed, or aged out and was removed, is not taken again.
--
-- KEYS[1] = q:slots:{q:conc:{keyId}}
-- ARGV[1] = requestId
-- ARGV[2] = lease_millis
--
-- Returns 1 if renewed, 0 if there is no such slot.

if not redis.call('ZSCORE', KEYS[1], ARGV[1]) then
    return 0
end

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local lease = tonumber(ARGV[2])

redis.call('ZADD', KEYS[1], now + lease, ARGV[1])
if redis.call('PTTL', KEYS[1]) < lease then
    redis.call('PEXPIRE', KEYS[1], lease)
end
return 1
