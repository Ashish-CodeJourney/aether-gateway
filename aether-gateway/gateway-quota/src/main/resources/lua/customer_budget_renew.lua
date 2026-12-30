-- Moves the deadline of what a request that is still running holds of its
-- customer's budget. A hold that was released is not taken again.
--
-- KEYS[1] = cb:{keyId:customerId}:yyyyMM:reserved
-- ARGV[1] = requestId
-- ARGV[2] = lease seconds
--
-- Returns 1 if renewed, 0 if there is no such hold.

local hold = redis.call('HGET', KEYS[1], ARGV[1])
if not hold then
    return 0
end
local now = tonumber(redis.call('TIME')[1])
redis.call('HSET', KEYS[1], ARGV[1], string.match(hold, '^%d+') .. ':' .. (now + tonumber(ARGV[2])))
return 1
