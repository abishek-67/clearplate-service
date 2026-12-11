-- Fixed-window atomic rate limiter.
-- KEYS[1]: rate limit bucket key
-- ARGV[1]: max allowed requests per window
-- ARGV[2]: window duration in seconds
-- Returns: { allowed (1 or 0), retry_after_seconds }
local current = redis.call('INCR', KEYS[1])
if current == 1 then
    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2]))
end

local ttl = redis.call('TTL', KEYS[1])
if ttl < 0 then
    ttl = tonumber(ARGV[2])
    redis.call('EXPIRE', KEYS[1], ttl)
end

if current > tonumber(ARGV[1]) then
    return {0, ttl}
end

return {1, ttl}
