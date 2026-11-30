-- Adds a finished turn's tokens and cost to an agent session's totals.
--
-- KEYS[1] = sess:{keyId}:{sessionId}
-- ARGV[1] = tokens
-- ARGV[2] = cost_micros
-- ARGV[3] = idle_ttl_seconds
--
-- Returns {turns, tokens, cost_micros} after the update.

local key = KEYS[1]
local tokens = redis.call('HINCRBY', key, 'tokens', tonumber(ARGV[1]))
local cost = redis.call('HINCRBY', key, 'cost_micros', tonumber(ARGV[2]))
local turns = tonumber(redis.call('HGET', key, 'turns') or '0')
redis.call('EXPIRE', key, tonumber(ARGV[3]))
return {turns, tokens, cost}
