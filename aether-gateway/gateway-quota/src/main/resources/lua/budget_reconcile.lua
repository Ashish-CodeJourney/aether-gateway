-- Replaces what a request reserved with what it used, in the monthly
-- counter it was reserved in. Applied once per request, however often and
-- however late it arrives.
--
-- What was reserved is read from the reservation, and taken back in full:
-- if Redis lost the counter but not the reservation, the counter goes below
-- zero, by what it had counted and lost. If the reservation is gone (Redis
-- evicted it, somebody deleted it) the gateway says what it had reserved,
-- of which no more is taken back than the counter holds: the counter may
-- be gone as well. A request that reserved nothing is charged its usage.
-- With a usage and a reserved amount of 0 this gives up a reservation
-- nobody knows the outcome of: it takes back what there is, and a
-- reservation that arrives later finds the settled mark and takes nothing.
--
-- KEYS[1] = q:tokens:{keyId}:{yyyyMM}
-- KEYS[2] = q:reserved:{KEYS[1]}:{requestId}
-- KEYS[3] = q:settled:{KEYS[1]}:{requestId}
-- ARGV[1] = actual_tokens
-- ARGV[2] = reserved_tokens      (what the gateway remembers, 0 if nothing)
-- ARGV[3] = settled_ttl_seconds  (longer than the same command can be on its way)
-- ARGV[4] = counter_ttl_seconds
--
-- Returns 1 if applied, 0 if this request had been settled before.

if not redis.call('SET', KEYS[3], '1', 'EX', tonumber(ARGV[3]), 'NX') then
    return 0
end

local actual = tonumber(ARGV[1])
local reserved = tonumber(redis.call('GET', KEYS[2]))
if not reserved then
    local current = tonumber(redis.call('GET', KEYS[1]) or '0')
    reserved = math.max(0, math.min(tonumber(ARGV[2]), current))
end

if actual ~= reserved then
    redis.call('INCRBY', KEYS[1], actual - reserved)
    if redis.call('TTL', KEYS[1]) < 0 then
        redis.call('EXPIRE', KEYS[1], tonumber(ARGV[4]))
    end
end
redis.call('DEL', KEYS[2])

return 1
