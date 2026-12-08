-- 布隆过滤器写入：把若干位下标置 1
-- KEYS[1] = bitmap key，ARGV = 位下标列表
for i = 1, #ARGV do
    redis.call('SETBIT', KEYS[1], tonumber(ARGV[i]), 1)
end
return 1
