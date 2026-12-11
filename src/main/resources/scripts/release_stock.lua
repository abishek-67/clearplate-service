-- Compensate / restore Redis stock only when keys still exist (preserving TTL expiry).
for i = 1, #KEYS do
    if redis.call('EXISTS', KEYS[i]) == 1 then
        redis.call('INCRBY', KEYS[i], tonumber(ARGV[i]))
    end
end
return 1
