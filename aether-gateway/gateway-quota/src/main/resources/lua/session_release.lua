-- Gives back a turn that was admitted but never ran (for example, the
-- key's monthly quota refused the request after the session admitted it).
--
-- KEYS[1] = sess:{keyId}:{sessionId}
--
-- Never takes the turn count below zero; does nothing for a missing key.

local key = KEYS[1]
local turns = tonumber(redis.call('HGET', key, 'turns') or '0')
if turns > 0 then
    redis.call('HINCRBY', key, 'turns', -1)
end
return turns
