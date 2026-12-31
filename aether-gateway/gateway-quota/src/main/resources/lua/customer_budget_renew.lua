-- Moves the deadlines of what requests that are still running hold of their
-- customer's budget. A hold that was released is not taken again.
--
-- KEYS[1]  = cb:{keyId:customerId}:yyyyMM:reserved
-- ARGV[1]  = lease seconds
-- ARGV[2+] = requestIds
--
-- Returns how many were renewed.

local deadline = tonumber(redis.call('TIME')[1]) + tonumber(ARGV[1])
local renewed = 0

for i = 2, #ARGV do
    local hold = redis.call('HGET', KEYS[1], ARGV[i])
    if hold then
        redis.call('HSET', KEYS[1], ARGV[i], string.match(hold, '^%d+') .. ':' .. deadline)
        renewed = renewed + 1
    end
end
return renewed
