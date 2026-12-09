-- Issue #110: fix an agent run's caller-declared limits on the session hash.
-- The first value sticks; later requests can only lower it.
--
-- KEYS[1] = sess:{keyId}:{sessionId}
-- ARGV[1] = requested run budget micros (-1 = not requested)
-- ARGV[2] = requested run max steps     (-1 = not requested)
-- ARGV[3] = idle_ttl_seconds
--
-- Returns {run_budget_micros, run_max_steps}; -1 = no run limit.

local key = KEYS[1]

local function tighten(field, requested)
    local current = tonumber(redis.call('HGET', key, field) or '-1')
    if requested >= 0 and (current < 0 or requested < current) then
        redis.call('HSET', key, field, requested)
        return requested
    end
    return current
end

local budget = tighten('run_budget_micros', tonumber(ARGV[1]))
local steps = tighten('run_max_steps', tonumber(ARGV[2]))
redis.call('EXPIRE', key, tonumber(ARGV[3]))
return {budget, steps}
