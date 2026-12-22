# Redis 主从复制与 Sentinel

默认 Compose 仍使用单节点。高可用模式使用 Redis 7.4，一主两从、三个 Sentinel，仲裁数 2。
Redis 负责异步复制，Sentinel 负责主库发现、故障判断、选主和重配复制关系。网关、用户、节目、交易、通知、支付、Agent 和管理服务经 Spring Data Redis 连接当前主库。登录会话、验证码、限流、座位预占等读写都走主库，避免复制滞后影响鉴权或抢座判断。

## 启动

在仓库根目录运行。需要支持 `!override` 的 Docker Compose（2.24.4 或更新版本）。先按 [README](../README.md) 填好 `docker/.env`，其中 `REDIS_PASSWORD` 不能为空。全栈启动在两种模式中选择一种。

```powershell
# 新环境选择哨兵模式
.\docker\build-and-run.ps1 -RedisSentinel
```

已打包并构建镜像时，可直接使用组合文件。后续管理同一套部署也要同时带上这两个文件。

```powershell
$ha = @('compose','-f','docker/docker-compose.yml','-f','docker/docker-compose.sentinel.yml')
docker @ha config --quiet
docker @ha up -d
docker @ha ps
docker @ha exec -T sentinel-1 sh -c 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli -p 26379 SENTINEL CKQUORUM ticket-master'
docker @ha exec -T sentinel-1 sh -c 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli -p 26379 SENTINEL get-master-addr-by-name ticket-master'
```

- 三个数据节点为 `redis`、`redis-b`、`redis-c`，初始主库为 `redis`，切换后用哨兵查询实际主库。三个哨兵为 `sentinel-1` 至 `sentinel-3`。数据端口 6379、哨兵端口 26379 只在容器内网可用。原单机宿主端口 26379 不再发布，宿主机直连的本地启动脚本仍使用原单机模式。
- 独立网络默认使用 `172.29.86.0/24`。三台数据节点尾号 11～13，哨兵尾号 21～23。若地址冲突，在首次启动前设置 `REDIS_HA_PREFIX` 为未使用的私有网段前三段。使用固定地址避免主库停机后 Docker DNS 解析失败导致哨兵长时间阻塞。
- Redis 开启 AOF。每个哨兵独立持久化配置和选举纪元。数据节点启动时等待至少两个哨兵返回相同主地址。无法启动时先检查哨兵日志、密码、地址和卷权限，避免手动把多个节点提升为主库。
- 本地部署复用一个密码做数据节点与哨兵鉴权，配置卷含敏感信息。已有哨兵卷会保留密码和地址，修改环境变量不能完成密码轮换或网段迁移。不要提交环境文件或复制运行时配置到仓库。

## 切换与回退

**单节点与哨兵模式的数据卷独立，启动不会迁移已有数据。** 两种模式共享 Compose 项目和应用容器，不能直接在运行中的业务栈上叠加启动。切换前先暂停流量与写入，核对待处理的订单、会话、限流规则等状态并备份原库。需要保留数据时，先在隔离环境演练恢复同一份一致性快照到新主并验证复制，再接入业务。新空库会丢失旧会话和动态状态，不能按普通缓存清空处理。

停止单机模式用 `docker compose -f docker/docker-compose.yml down`。停止高可用模式用 `docker @ha down`。两者都保留数据卷。回退时需先停止高可用栈、核对切换后的数据差异，避免恢复过期会话或丢失新写入，再按原单机模式启动。不要对业务项目使用 `down -v`。

## 隔离演练

执行以下命令只构建网关及其依赖并启动临时测试栈。需要 JDK 21、Python 3、Docker 和 Maven。

```powershell
mvn -B -ntp -pl ticket-services/ticket-gateway -am -DskipTests package
python tools/ci/check_redis_sentinel.py
```

测试使用独立 Compose 项目、随机密码、临时网络和卷，默认测试网段为 `172.29.87.0/24`。流程如下。

1. 核对八个服务合并后的哨兵配置，等待三个哨兵确认同一个主库与两个在线副本。
2. 从网关构建产物加载 Spring Data Redis 和 Lettuce，保持同一个 Java 进程进行同步和响应式交叉读写，确认标记复制到两个从库。
3. 停止测试主库。要求三个哨兵收敛到同一个新主，原进程自动恢复写入，已复制的标记仍可读取。
4. 启动旧主并确认其作为从库接收新写入。保留卷重建六个容器，重新确认主库和数据。退出时清理本次测试项目。

演练覆盖客户端连接与复制链路，未覆盖完整购票流程。切换窗口可能发生超时，业务请求仍需幂等和重试。复制是异步的，最新写入可能在主库故障后丢失。不要把 Redis 作为交易库存或资金的唯一依据。同机部署只能验证进程级故障，宿主机宕机仍会同时影响所有节点。生产环境应分散至独立故障域。详见 [Sentinel](https://redis.io/docs/latest/operate/oss_and_stack/management/sentinel/) 和 [Redis 复制](https://redis.io/docs/latest/operate/oss_and_stack/management/replication/)。
