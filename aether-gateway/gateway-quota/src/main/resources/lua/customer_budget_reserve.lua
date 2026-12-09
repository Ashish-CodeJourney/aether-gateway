-- Issue #109: atomically admit a request against a customer's monthly
-- dollar budget, reserving its estimated cost while it is in flight.
-- Amounts are integer micro-dollars. Reservations carry their own expiry
-- so one lost to a crashed gateway stops counting after the TTL.
--
-- KEYS[1] = cb:{keyId:customerId}:yyyyMM:spent
-- KEYS[2] = cb:{keyId:customerId}:yyyyMM:reserved   (hash requestId -> "micros:expiresAt")
-- KEYS[3] = cb:reservation:{requestId}               (-> KEYS[2], for release)
-- ARGV[1] = limit micros
-- ARGV[2] = estimate micros
-- ARGV[3] = requestId
-- ARGV[4] = reservation ttl seconds
-- ARGV[5] = monthly counter ttl seconds
--
-- Returns 1 when admitted, 0 when the budget would be exceeded.

local now = tonumber(redis.call('TIME')[1])
local limit = tonumber(ARGV[1])
local estimate = tonumber(ARGV[2])

local reserved = 0
local entries = redis.call('HGETALL', KEYS[2])
for i = 1, #entries, 2 do
    local micros, expires = string.match(entries[i + 1], '^(%d+):(%d+)$')
    if tonumber(expires) < now then
        redis.call('HDEL', KEYS[2], entries[i])
    else
        reserved = reserved + tonumber(micros)
    end
end

local spent = tonumber(redis.call('GET', KEYS[1]) or '0')
if spent >= limit or spent + reserved + estimate > limit then
    return 0
end

local ttl = tonumber(ARGV[4])
redis.call('HSET', KEYS[2], ARGV[3], estimate .. ':' .. (now + ttl))
redis.call('EXPIRE', KEYS[2], tonumber(ARGV[5]))
redis.call('SET', KEYS[3], KEYS[2], 'EX', ttl)
return 1
