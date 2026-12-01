# SlotFlow（刻约 / 时序履约）

**SlotFlow** 是一个面向连锁品牌（餐饮 / 养生理疗 / 亲子乐园 / 宠物洗护等）的 **O2O 套餐券「在线购券 + 分时段到店预约 + 约满候补 + 门店扫码核销 + 随时退防资损 + 总部巡检对账」** 全链路高并发履约系统。

项目基于 Spring Boot 3.5.14 + Java 17 多模块交易底座（`waynboot-mall`）进行深度重构与业务升级，完整覆盖 **顾客 H5 端 / 门店店员核销端 / 品牌总部后台** 三大角色真实业务闭环，并在分布式锁、多级缓存治理、高并发抢约、Outbox 可靠消息、防资损状态机与自动对账自愈上构建了可直接量化验收的工程实践。

---

## 一、系统总体架构

```mermaid
flowchart TB
    subgraph Clients["三大业务终端"]
        C1["顾客 H5 / 小程序端<br/>(买券 / 附近门店 / 分时预约 / 候补 / 取消退款)"]
        C2["门店店员核销端<br/>(门店隔离 / 扫码输码核销 / 今日排桌看板)"]
        C3["品牌总部运营后台<br/>(套餐门店配置 / 批量放号 / 经营看板 / 异常补发对账)"]
    end

    subgraph Gateways["API 入口层"]
        MAPI["waynboot-mobile-api (Sa-Token)"]
        AAPI["waynboot-admin-api (Spring Security + JWT)"]
    end

    subgraph Domains["领域能力层"]
        TRADE["waynboot-domain-trade<br/>订单 / 支付 / 退款 / Outbox 本地消息表"]
        FULFILL["waynboot-domain-fulfillment<br/>门店排班 / 权益发券 / V1&V2 预约 / 候补 / 核销 / 防资损 / 对账"]
        OTHER["goods / inventory / promotion / cart"]
    end

    subgraph Infra["高并发与一致性基础设施"]
        REDIS["Redis + Redisson<br/>RLock WatchDog · BloomFilter · CacheGuard<br/>Lua 限流与预扣 · GEO+Pipeline · ZSet · HLL · BitMap"]
        MYSQL["MySQL (InnoDB)<br/>条件更新 CAS · 唯一核销流水键 · Outbox 表 · ShedLock"]
        MQ["RabbitMQ + Delay Exchange<br/>发券 · 提醒 · 开场前60m提醒 · 爽约检测 · 候补顺延转正"]
        CONS["waynboot-message-consumer<br/>幂等消费模板 + 状态回查回调"]
    end

    C1 --> MAPI
    C2 --> AAPI
    C3 --> AAPI
    MAPI --> TRADE
    MAPI --> FULFILL
    MAPI --> OTHER
    AAPI --> TRADE
    AAPI --> FULFILL
    AAPI --> OTHER
    FULFILL --> REDIS
    FULFILL --> MYSQL
    TRADE --> MYSQL
    TRADE -- "Outbox Relay" --> MQ
    MQ --> CONS
    CONS -- "/callback/fulfillment/*" --> MAPI
```

---

## 二、核心技术亮点（全面覆盖并超越常规点评类项目）

| 维度 | SlotFlow 工程实现 | 关键代码入口 |
| :--- | :--- | :--- |
| **修复真实底座 Bug + Redisson** | 重构原有手写 `RedisLock` 存在的 4 大并发隐患（expire 单位混用、每锁新建线程池泄漏、ThreadLocal 泄漏、非计数可重入），迁移至 Redisson `RLock` + WatchDog 自动续期；修复 `CouponAcquireSupport` 事务包锁导致的并发超领问题 | [RedisLock.java](waynboot-data/waynboot-data-redis/src/main/java/com/wayn/data/redis/manager/RedisLock.java)<br/>[RedissonConfig.java](waynboot-data/waynboot-data-redis/src/main/java/com/wayn/data/redis/config/RedissonConfig.java)<br/>[CouponAcquireSupport.java](waynboot-domain-promotion/src/main/java/com/wayn/domain/promotion/support/CouponAcquireSupport.java) |
| **缓存全套治理 + 动静分离** | 封装 `CacheGuardClient`：布隆过滤器 + 空值哨兵防穿透；互斥锁（门店档案）+ 逻辑过期异步重建（时段列表）防击穿；0~15% 随机 TTL 抖动防雪崩；时段静态信息与实时剩余名额彻底分离，由 Redis Pipeline 批量合并 | [CacheGuardClient.java](waynboot-data/waynboot-data-redis/src/main/java/com/wayn/data/redis/manager/CacheGuardClient.java)<br/>[StoreBrowseServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/StoreBrowseServiceImpl.java) |
| **V1 vs V2 高并发预约演进** | 同接口支持 `V1_MYSQL_CAS`（基准版）与 `V2_REDIS_LUA`（高并发版）动态切换压测：双层 Lua 令牌桶防刷 + 单段 Lua 原子预占防超卖与同券重约 + DB 失败按 `requestId` 精确回滚 + Redis 宕机自动降级 `V2_FALLBACK_MYSQL` | [ReservationServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/ReservationServiceImpl.java)<br/>[SlotReservationRateLimiter.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/support/SlotReservationRateLimiter.java) |
| **三方并发防资损状态机** | 统一收敛 `EntitlementStateMachine` 与 `ReservationStateMachine`；取消 / 核销 / 退款全部执行**权益级锁外置事务 + 双状态机 CAS + 唯一核销流水键 `VERIFY:{reservationId}`**；多权益订单退款按 `entitlementId` 升序加锁防死锁 | [ClerkVerificationServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/ClerkVerificationServiceImpl.java)<br/>[PackageRefundGuardServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/PackageRefundGuardServiceImpl.java)<br/>[ReservationLifecycleServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/ReservationLifecycleServiceImpl.java) |
| **Redis 多数据结构实战** | `GEO + Pipeline` 附近有空位门店检索；`ZSet + Lua ZPOPMIN` 严格 FIFO 候补顺延转正（失效自动跳过、失竞原序放回）；`HyperLogLog` 门店单日与 N 日合并去重 UV；`BitMap` 顾客月度到店核销打卡 | [RedisCache.java](waynboot-data/waynboot-data-redis/src/main/java/com/wayn/data/redis/manager/RedisCache.java)<br/>[WaitlistServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/WaitlistServiceImpl.java) |
| **Outbox + 延迟队列 + 消费回查** | 预约成功提醒、开场前 60m 提醒、超时爽约检测、取消/加号候补转正全部经由事务内 Outbox 落库 + RabbitMQ 延迟队列投递；消费端幂等并回查最新状态，彻底杜绝“已取消仍收提醒”脏消息 | [FulfillmentRabbitConfig.java](waynboot-message/waynboot-message-core/src/main/java/com/wayn/message/core/config/FulfillmentRabbitConfig.java)<br/>[FulfillmentNotifyServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/FulfillmentNotifyServiceImpl.java) |
| **ShedLock 自动对账与补偿台** | `@SchedulerLock` 守护每小时 DB 有效预约账本对账 + 每 5 分钟 Redis 余量快照漂移校准 + 每日自动放号与过期清理；运营后台支持异常 Outbox 一键重投及人工触发对账审计 | [SlotReconciliationServiceImpl.java](waynboot-domain-fulfillment/src/main/java/com/wayn/domain/fulfillment/service/impl/SlotReconciliationServiceImpl.java)<br/>[FulfillmentGovernanceScheduledTask.java](waynboot-admin-api/src/main/java/com/wayn/admin/api/schedule/FulfillmentGovernanceScheduledTask.java)<br/>[AdminFulfillmentOpsController.java](waynboot-admin-api/src/main/java/com/wayn/admin/api/controller/fulfillment/AdminFulfillmentOpsController.java) |

---

## 三、三方并发防资损状态机

```mermaid
stateDiagram-v2
    [*] --> UNUSED : 支付成功 Outbox 幂等发券
    UNUSED --> WAITLISTED : 约满加入 Redis ZSet 候补
    WAITLISTED --> UNUSED : 取消候补
    WAITLISTED --> RESERVED : 释位/加号 ZPOPMIN 自动顺延转正
    UNUSED --> RESERVED : V1/V2 分时段预约锁位
    RESERVED --> UNUSED : 截止前取消释位 / 超时爽约释放
    RESERVED --> VERIFIED : 店员扫码核销 (锁外置 + 双CAS + 唯一流水)
    UNUSED --> REFUNDING : 申请退款 (升序多锁防死锁)
    WAITLISTED --> REFUNDING : 申请退款 (自动移出候补)
    RESERVED --> REFUNDING : 申请退款 (自动取消预约释位)
    REFUNDING --> REFUNDED : 退款渠道确认成功
    REFUNDING --> UNUSED : 退款驳回恢复
    UNUSED --> EXPIRED : ShedLock 定时过期清理
    VERIFIED --> [*] : 订单联动完成 + 解锁评价 + BitMap 打卡
```

---

## 四、可复现压测对比与故障注入实测结果

以下数据均由自动化测试套件 [FulfillmentConcurrencyBenchmarkTest.java](waynboot-domain-fulfillment/src/test/java/com/wayn/domain/fulfillment/benchmark/FulfillmentConcurrencyBenchmarkTest.java) 与 [FulfillmentFaultInjectionTest.java](waynboot-domain-fulfillment/src/test/java/com/wayn/domain/fulfillment/benchmark/FulfillmentFaultInjectionTest.java) 实跑采集，随时可通过 `mvn test` 一键复现（另附 [JMeter 压测计划](benchmark/slotflow-jmeter-plan.jmx)）。

### 1. 实验 A：热门门店时段列表读缓存压测（32 线程 · 640 稳态请求 + 32 冷击穿 + 100 穿透攻击）

| 方案 | 吞吐量 (QPS) | Avg 耗时 | P95 耗时 | P99 耗时 | MySQL 回源次数 | 非法 ID 穿透打库 |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| 无缓存直连 DB（基准） | 3,295.4 | 9.48 ms | 10.05 ms | 10.08 ms | 640 次 | 未防护 |
| **动静分离缓存（布隆 + 互斥锁 + 逻辑过期 + Pipeline）** | **21,841.2 (6.6x)** | **1.43 ms (-84.9%)** | **4.22 ms (-58.0%)** | **6.19 ms (-38.6%)** | **2 次 (-99.7%)** | **0 次（100/100 拦截）** |

### 2. 实验 B：热门时段高并发抢约压测（20 个名额 vs 300 独立有效权益，64 线程同时冲锋）

| 并发方案 | 成功预约 / 最终已约 | 超卖数 | MySQL 行锁写尝试 | 吞吐量 (QPS) | Avg 耗时 | P95 耗时 | P99 耗时 |
| :--- | :---: | :---: | ---: | ---: | ---: | ---: | ---: |
| `V1_MYSQL_CAS`（直连 DB 条件更新） | 20 / 20 | 0 | 300 次 | 395.3 | 144.45 ms | 294.44 ms | 314.67 ms |
| **`V2_REDIS_LUA`（令牌桶 + Lua 原子预占）** | **20 / 20** | **0** | **20 次 (-93.3%)** | **5,382.6 (13.6x)** | **2.86 ms (-98.0%)** | **13.08 ms (-95.6%)** | **47.94 ms (-84.8%)** |

> 补充验证：同一张套餐权益 50 并发抢约同一时段，严格仅成功 **1 次**，其余 49 次失败事务与 Redis 预扣名额均精确回滚（`dbBooked=1, redisRemain=19`）。

### 3. 实验 C：高并发冲突与零资损压测

| 冲突场景 | 并发规模 | 验证结论 |
| :--- | :--- | :--- |
| **C1：重复扫码核销** | 100 线程同时提交同一核销码 | **1 次成功 / 99 次拦截**，仅落 **1 条** `VERIFY:{reservationId}` 流水，`P99 = 6.26ms` |
| **C2：取消预约 vs 店员核销** | 20 轮双线程同毫秒竞态 | **20/20 严格二选一**，状态/名额/流水 **0 次不一致** |
| **C3：订单退款 vs 店员核销** | 20 轮双线程同毫秒竞态 | **20/20 严格二选一**，杜绝“既退款又核销”，**0 资损** |
| **C4：重复点击取消预约** | 50 线程并发重复取消 | 门店名额仅释放 **1 次**（绝不减负），候补转正 Outbox 仅写入 **1 条** |

### 4. 三大典型生产故障注入与自愈演练

| 故障注入场景 | 注入方式 | 自愈与验收结果 |
| :--- | :--- | :--- |
| **故障 1：MQ 重复投递 / 人工重投** | 20 并发重投发券消息；对已取消/退款中预约重投提醒；1 空位重投 5 次候补转正 | 发券由 `(order_goods_id, item_seq)` 唯一键严格落库 2 张；脏提醒 **2/2 拦截**；候补仅转正 1 人，第 2 人原序放回 ZSet |
| **故障 2：RabbitMQ 宕机** | 断开 MQ 后执行取消预约，触发 Relay 失败后恢复 MQ | 业务照常提交并落 2 条 Outbox；宕机期标记 `RETRY`；MQ 恢复后 Relay 自动补发并完成顺延候补转正 |
| **故障 3：Redis 宕机 + 数据漂移** | Lua 抛出连接异常发起 80 并发预约（10 名额）；随后注入 DB/Redis 漂移 | 自动平滑降级 `V2_FALLBACK_MYSQL` 成功预约 **10/10 零超卖**；恢复后对账任务自动修复 DB（`8 -> 10`）与 Redis（`99 -> 0`）并落审计日志 |

---

## 五、模块结构

```text
SlotFlow
├── waynboot-admin-api              门店店员核销端 + 品牌总部后台接口 + ShedLock 定时治理任务
├── waynboot-mobile-api             顾客 H5 端接口（Sa-Token）+ MQ 履约回调入口
├── waynboot-domain-api             跨领域契约（实体 / Mapper / Service 接口 / VO / 枚举）
├── waynboot-domain-fulfillment     SlotFlow 核心履约领域（门店/时段/权益/预约/候补/核销/防资损/看板/对账）
├── waynboot-domain-trade           订单 / 支付 / 退款 / Outbox 本地消息中继与补偿
├── waynboot-domain-goods           商品与到店套餐配置扩展
├── waynboot-domain-inventory       库存冻结与对账
├── waynboot-domain-promotion       优惠券（已修复并发事务锁顺序）/ 秒杀 / 营销
├── waynboot-domain-cart            购物车
├── waynboot-data
│   ├── waynboot-data-redis         Redisson 分布式锁 / CacheGuardClient / Lua / GEO / ZSet / HLL / BitMap
│   └── waynboot-data-elastic       Elasticsearch 检索
├── waynboot-message
│   ├── waynboot-message-core       RabbitMQ 交换机/队列/延迟队列配置（含履约拓扑）
│   └── waynboot-message-consumer   4 个履约幂等消费者 + 交易消费者
├── waynboot-payment-channel        微信 / 支付宝 / 易支付渠道适配
├── db-init/fulfillment_booking.sql SlotFlow 8 张核心履约表 + 演示门店与排班种子数据
├── benchmark/                      JMeter 压测脚本与压测执行说明
└── slotflow-web/                   Vue 3 + TypeScript + Tailwind v4 现代化三端工作台（顾客H5 / 店员核销台 / 品牌总部后台）
```

---

## 六、核心 API 速览

### 顾客端（`waynboot-mobile-api`）
- `GET /fulfillment/stores/nearby`：附近有空位门店检索（`Redis GEO + Pipeline`）
- `GET /fulfillment/stores/{storeId}/slots`：门店分时段余量查询（动静分离缓存 + `HyperLogLog` UV）
- `GET /fulfillment/entitlements/my`：我的套餐卡包（聚合预约与核销码状态）
- `GET /fulfillment/entitlements/checkin/monthly`：月度到店核销打卡统计（`Redis BitMap`）
- `POST /fulfillment/reservations`：创建分时段预约（支持 `mode=V1_MYSQL_CAS | V2_REDIS_LUA`）
- `POST /fulfillment/reservations/{id}/cancel`：自主取消预约并释放名额（触发候补顺延）
- `POST /fulfillment/waitlist/join` / `POST /fulfillment/waitlist/{id}/cancel` / `GET /fulfillment/waitlist/my`：约满候补排队与实时顺位查询

### 门店店员核销端（`waynboot-admin-api`）
- `POST /shop/fulfillment/clerk/verify`：扫码 / 输码核销（强制 `sys_user.store_id` 门店隔离 + 四重防错）
- `GET /shop/fulfillment/clerk/board`：门店今日分时段预约与核销进度看板
- `GET /shop/fulfillment/clerk/flows`：门店核销流水查询

### 品牌总部运营与治理后台（`waynboot-admin-api`）
- `GET/POST/PUT/DELETE /shop/fulfillment/stores/**`：门店 CRUD、停营业与 GEO / 布隆 / 缓存预热
- `POST /shop/fulfillment/slots/templates` / `release` / `adjust`：排班模板维护、按工作日/周末批量放号、临时加减号（加号自动触发候补转正）
- `GET /shop/fulfillment/dashboard/overview`：总部履约经营看板（`HyperLogLog` UV、核销率、爽约率、热门套餐排行、黄金时段满载预警）
- `GET/POST /shop/fulfillment/ops/**`：异常 Outbox 检索与一键重投、人工触发 DB/Redis 名额对账与审计日志查询

---

## 七、快速运行与验证（前端 + 后端完整命令）

### 环境要求
- **后端**：JDK 17、Maven 3.9+（全链路联调需 MySQL 8、Redis 6+、RabbitMQ 含延迟交换机插件）
- **前端**：Node.js 20+（推荐 Node 22/24）

### 1. 一键运行现代化三端前端工作台（开箱即用演示模式 / 实时联调模式）

```bash
cd slotflow-web
npm install
npm run dev
# 浏览器打开 http://localhost:5173
# 默认开启「三端联动演示模式」，零中间件即可在浏览器完整演示顾客 H5 / 店员核销 / 总部看板联动；
# 点击右上角「真实后端 API 模式」并配置 Token，即可直接通过 Vite 代理联调本地 82 / 81 后端接口。
```

### 2. 一键编译并运行后端全量单测 + 并发压测 + 故障注入验收（271 用例）

```bash
# macOS (Homebrew OpenJDK 17)
JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home mvn test

# 仅运行 Phase 7 并发压测与故障注入套件
JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
  mvn -pl waynboot-domain-fulfillment -am test \
  -Dtest=FulfillmentConcurrencyBenchmarkTest,FulfillmentFaultInjectionTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

### 3. 启动全链路后端服务（联调真实 MySQL / Redis / RabbitMQ）

```bash
# ① 启动基础设施（若本机已安装 Docker）
docker compose up -d

# ② 初始化 SlotFlow 履约数据表与演示种子数据
mysql -u root -p waynboot_mall < db-init/fulfillment_booking.sql

# ③ 先编译安装全部内部模块到本地 Maven 仓库
JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home mvn clean install -DskipTests

# ④ 分 3 个终端分别启动三大后端进程：
# 终端 1：总部后台 + 店员核销端 (http://localhost:81)
JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
  mvn -pl waynboot-admin-api spring-boot:run

# 终端 2：顾客 H5 端 API (http://localhost:82)
JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
  mvn -pl waynboot-mobile-api spring-boot:run

# 终端 3：RabbitMQ 异步履约与延迟消息消费者 (http://localhost:85)
JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
  mvn -pl waynboot-message/waynboot-message-consumer spring-boot:run
```
