-- Atomic multi-key stock reservation gate.
-- Returns:
--   -1 if any key is missing (cache miss -> fallback to PostgreSQL)
--    0 if any key has insufficient stock (fast-reject 409)
--    1 if all keys were atomically decremented
for i = 1, #KEYS do
    local current = redis.call('GET', KEYS[i])
    if not current then
        return -1
    end
    if tonumber(current) < tonumber(ARGV[i]) then
        return 0
    end
end

for i = 1, #KEYS do
    redis.call('DECRBY', KEYS[i], tonumber(ARGV[i]))
end

return 1
