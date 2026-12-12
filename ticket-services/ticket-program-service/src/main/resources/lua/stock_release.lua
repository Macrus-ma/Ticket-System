-- 库存释放脚本：只做回补，不做上限校验（回补量来自已扣减流水，总库存上限由 DB 的 total_stock 约束）。
-- KEYS[1] = ticket:stock:{programId}
-- ARGV[1] = categoryId
-- ARGV[2] = quantity
-- 返回：>=0 回补后的余量；-1 余票 hash 或票档字段不存在（TTL 已过期），调用方跳过缓存回补
local stockKey = KEYS[1]
local categoryId = ARGV[1]
local quantity = tonumber(ARGV[2])

if quantity == nil or quantity <= 0 then
    return -1
end

if redis.call('HEXISTS', stockKey, categoryId) == 0 then
    return -1
end

return redis.call('HINCRBY', stockKey, categoryId, quantity)
