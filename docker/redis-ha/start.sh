#!/bin/sh
set -eu
umask 077
: "${REDIS_PASSWORD:?Redis password required}"
self=$(hostname -i | cut -d " " -f 1)
export REDISCLI_AUTH="$REDIS_PASSWORD"
# 配置文件按字节转义密码，不把凭据拼进命令参数。
secret=$(printf %s "$REDIS_PASSWORD" | od -An -v -tx1 | tr -d ' \n' | sed 's/../\\x&/g')

if [ "$1" = sentinel ]; then
    # Sentinel 会重写配置并记录选举纪元、节点 ID 和新主地址，重启时必须保留。
    if [ ! -s sentinel.conf ]; then
        cat > sentinel.tmp <<EOF
port 26379
dir /data
requirepass "$secret"
sentinel announce-ip $self
sentinel monitor ticket-master $REDIS_HA_PREFIX.11 6379 2
sentinel auth-pass ticket-master "$secret"
sentinel down-after-milliseconds ticket-master 5000
sentinel failover-timeout ticket-master 60000
sentinel parallel-syncs ticket-master 1
EOF
        mv sentinel.tmp sentinel.conf
    fi
    exec redis-server /data/sentinel.conf --sentinel
fi

# 旧主重启时也以哨兵记录为准，不能按固定容器名恢复成主库。
while :; do
    primary=$(
        for node in "$REDIS_HA_PREFIX.21" "$REDIS_HA_PREFIX.22" "$REDIS_HA_PREFIX.23"; do
            timeout 2 redis-cli --raw -h "$node" -p 26379 SENTINEL get-master-addr-by-name ticket-master 2>/dev/null |
                head -n 1
        done | sort | uniq -d
    )
    case "$primary" in
        "$REDIS_HA_PREFIX.11"|"$REDIS_HA_PREFIX.12"|"$REDIS_HA_PREFIX.13") break ;;
    esac
    sleep 1
done
cat > redis.conf <<EOF
dir /data
appendonly yes
requirepass "$secret"
masterauth "$secret"
replica-announce-ip $self
replica-read-only yes
EOF
if [ "$primary" != "$self" ]; then
    echo "replicaof $primary 6379" >> redis.conf
fi
exec redis-server /data/redis.conf
