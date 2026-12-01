# SlotFlow 并发压测与故障注入指南

本项目提供**两套互补的验证手段**：
1. **零中间件自动化并发与故障注入测试（推荐一键复现）**：直接驱动真实业务 Service、状态机、缓存防击穿/穿透组件与 Spring 事务回滚，随时可通过 `mvn test` 复现全部 6 项压测/冲突指标与 3 大生产故障自愈链路。
2. **全链路 HTTP JMeter 压测计划**：在本地或测试环境拉起 MySQL + Redis + RabbitMQ 与 `mobile-api` / `admin-api` 后，用于采集真实网络 IO 与 InnoDB 行锁压测报告。

---

## 一、一键运行自动化并发压测与故障注入套件

```bash
mvn -pl waynboot-domain-fulfillment -am test \
  -Dtest=FulfillmentConcurrencyBenchmarkTest,FulfillmentFaultInjectionTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

用例清单：
- `FulfillmentConcurrencyBenchmarkTest`
  - `experimentA_readCacheVsNoCacheAndPenetrationBreakdown`：无缓存直连 DB vs 动静分离缓存（含 32 并发冷缓存防击穿 + 100 并发非法 ID 布隆防穿透）
  - `experimentB_v1MysqlCasVsV2RedisLuaContention`：20 名额 vs 300 并发独立权益抢约（`V1_MYSQL_CAS` vs `V2_REDIS_LUA`）+ 50 并发同权益防重约与事务/Redis 双回滚
  - `experimentC1_hundredThreadsDuplicateVerifyOnlyOneFlow`：100 线程并发扫同一核销码仅落 1 条流水
  - `experimentC2_concurrentCancelVsVerifyAlwaysConsistent`：20 轮并发「取消预约 vs 店员核销」零状态漂移
  - `experimentC3_concurrentRefundVsVerifyZeroFundLoss`：20 轮并发「订单退款 vs 店员核销」零资损
  - `experimentC4_fiftyThreadsDuplicateCancelReleasesSlotExactlyOnce`：50 线程并发重复取消仅释位 1 次、仅发 1 条候补转正消息
- `FulfillmentFaultInjectionTest`
  - `fault1_duplicateMessageDeliveryIdempotency`：发券 20 并发重投幂等 + 已取消/退款预约防脏提醒 + 候补转正 5 次重投不超卖
  - `fault2_mqOutageOutboxRelayAndRecovery`：RabbitMQ 宕机期间本地 Outbox 落库重试，恢复后 Relay 自动补发完成候补转正
  - `fault3_redisOutageGracefulDegradationAndReconcileSelfHealing`：Redis 宕机自动降级 `V2_FALLBACK_MYSQL` 零超卖，恢复后对账任务自动校准 DB 与 Redis 漂移

---

## 二、全链路 HTTP JMeter 压测（连接真实 MySQL / Redis / RabbitMQ）

1. 启动基础设施与后端服务（执行 `db-init/fulfillment_booking.sql` 初始化门店、时段与演示数据）。
2. 在 `benchmark/` 目录下准备 `entitlements.csv`（格式：`USER_TOKEN,ENTITLEMENT_ID`）。
3. 分别以 V1 与 V2 模式运行 JMeter 对比：

```bash
# V1 基准版（直连 MySQL 条件更新）
jmeter -n -t benchmark/slotflow-jmeter-plan.jmx \
  -Jreserve.mode=V1_MYSQL_CAS -Jstore.id=1 -Jslot.id=101 \
  -l benchmark/result-v1.jtl -e -o benchmark/report-v1

# V2 高并发版（Redis Lua 令牌桶 + 原子预扣 + DB 兜底）
jmeter -n -t benchmark/slotflow-jmeter-plan.jmx \
  -Jreserve.mode=V2_REDIS_LUA -Jstore.id=1 -Jslot.id=102 \
  -l benchmark/result-v2.jtl -e -o benchmark/report-v2
```
