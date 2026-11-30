-- Runaway guard: atomically compare an agent session's running totals
-- with its caps and, if none is reached, count one more turn.
--
-- KEYS[1] = sess:{keyId}:{sessionId}   (hash: turns, tokens, cost_micros)
-- ARGV[1] = max_spend_micros   (-1 = uncapped)
-- ARGV[2] = max_turns          (-1 = uncapped)
-- ARGV[3] = max_tokens         (-1 = uncapped)
-- ARGV[4] = idle_ttl_seconds
--
-- Returns {outcome, turns, tokens, cost_micros}; outcome 0 = admitted,
-- 1 = budget exceeded (spend or tokens), 2 = turn limit.

local key = KEYS[1]
local max_spend = tonumber(ARGV[1])
local max_turns = tonumber(ARGV[2])
local max_tokens = tonumber(ARGV[3])
local ttl = tonumber(ARGV[4])

local turns = tonumber(redis.call('HGET', key, 'turns') or '0')
local tokens = tonumber(redis.call('HGET', key, 'tokens') or '0')
local cost = tonumber(redis.call('HGET', key, 'cost_micros') or '0')

if max_spend >= 0 and cost >= max_spend then
    return {1, turns, tokens, cost}
end
if max_tokens >= 0 and tokens >= max_tokens then
    return {1, turns, tokens, cost}
end
if max_turns >= 0 and turns >= max_turns then
    return {2, turns, tokens, cost}
end

turns = redis.call('HINCRBY', key, 'turns', 1)
redis.call('EXPIRE', key, ttl)
return {0, turns, tokens, cost}
