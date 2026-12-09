-- Issue #109: drop a request's customer budget reservation (idempotent).
--
-- KEYS[1] = cb:reservation:{requestId}
-- ARGV[1] = requestId

local reservations = redis.call('GET', KEYS[1])
if reservations then
    redis.call('HDEL', reservations, ARGV[1])
    redis.call('DEL', KEYS[1])
end
return 1
