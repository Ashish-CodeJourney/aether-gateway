-- Moves the deadlines of the slots of requests that are still running. A
-- slot that was freed, or aged out and was removed, is not taken again.
--
-- KEYS[1]  = q:slots:{q:conc:{keyId}}
-- ARGV[1]  = lease_millis
-- ARGV[2+] = requestIds
--
-- Returns how many were renewed.

local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)
local lease = tonumber(ARGV[1])
local renewed = 0

for i = 2, #ARGV do
    if redis.call('ZSCORE', KEYS[1], ARGV[i]) then
        redis.call('ZADD', KEYS[1], now + lease, ARGV[i])
        renewed = renewed + 1
    end
end
if renewed > 0 and redis.call('PTTL', KEYS[1]) < lease then
    redis.call('PEXPIRE', KEYS[1], lease)
end
return renewed
