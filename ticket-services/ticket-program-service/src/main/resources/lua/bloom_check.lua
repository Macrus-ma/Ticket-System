-- 布隆过滤器查询：所有位都为 1 才返回 1（可能存在），任一位为 0 返回 0（一定不存在）
-- KEYS[1] = bitmap key，ARGV = 位下标列表
for i = 1, #ARGV do
    if redis.call('GETBIT', KEYS[1], tonumber(ARGV[i])) == 0 then
        return 0
    end
end
return 1
