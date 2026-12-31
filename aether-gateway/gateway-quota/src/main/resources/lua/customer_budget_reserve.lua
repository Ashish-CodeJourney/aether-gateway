-- Atomically admits a request against a customer's monthly dollar budget,
-- holding its estimated cost while it is in flight. Amounts are integer
-- micro-dollars. Every hold has a deadline of its own, by the clock of
-- Redis, so one that is never released (its gateway was killed) stops
-- counting then. Safe to run again for the same request.
--
-- KEYS[1] = cb:{keyId:customerId}:yyyyMM:spent
-- KEYS[2] = cb:{keyId:customerId}:yyyyMM:reserved   (hash requestId -> "micros:deadline", epoch seconds)
-- ARGV[1] = limit micros
-- ARGV[2] = estimate micros
-- ARGV[3] = requestId
-- ARGV[4] = lease seconds
-- ARGV[5] = monthly counter ttl seconds
--
-- Returns 1 when admitted, 0 when the budget would be exceeded.

local now = tonumber(redis.call('TIME')[1])
local limit = tonumber(ARGV[1])
local estimate = tonumber(ARGV[2])

local reserved = 0
local entries = redis.call('HGETALL', KEYS[2])
for i = 1, #entries, 2 do
    local micros, deadline = string.match(entries[i + 1], '^(%d+):(%d+)$')
    if tonumber(deadline) < now then
        redis.call('HDEL', KEYS[2], entries[i])
    elseif entries[i] ~= ARGV[3] then
        reserved = reserved + tonumber(micros)
    end
end

local spent = tonumber(redis.call('GET', KEYS[1]) or '0')
if spent >= limit or spent + reserved + estimate > limit then
    return 0
end

redis.call('HSET', KEYS[2], ARGV[3], ARGV[2] .. ':' .. (now + tonumber(ARGV[4])))
redis.call('EXPIRE', KEYS[2], tonumber(ARGV[5]))
return 1
