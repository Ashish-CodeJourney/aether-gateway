-- Adds a finished request's cost to its customer's month, once: the client
-- sends a command twice when a connection breaks before its answer.
--
-- KEYS[1] = cb:{keyId:customerId}:yyyyMM:spent
-- KEYS[2] = cb:{keyId:customerId}:yyyyMM:charged:{chargeId}   (exists once this charge was applied)
-- ARGV[1] = cost micros
-- ARGV[2] = monthly counter ttl seconds
-- ARGV[3] = charged ttl seconds (longer than the same command can be on its way)
--
-- Returns 1 if applied, 0 if this charge had been applied before.

if not redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[3]), 'NX') then
    return 0
end
redis.call('INCRBY', KEYS[1], ARGV[1])
redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))
return 1
