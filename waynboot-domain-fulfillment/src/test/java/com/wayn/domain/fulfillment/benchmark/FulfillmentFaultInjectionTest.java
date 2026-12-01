package com.wayn.domain.fulfillment.benchmark;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopSlotReconcileLog;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopWaitlistRecord;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.enums.WaitlistStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopSlotReconcileLogMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopWaitlistRecordMapper;
import com.wayn.domain.api.fulfillment.request.ReservationCreateReqVO;
import com.wayn.domain.api.fulfillment.response.ReservationResVO;
import com.wayn.domain.api.fulfillment.response.SlotReconcileSummaryResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.api.trade.entity.Order;
import com.wayn.domain.api.trade.entity.OrderGoods;
import com.wayn.domain.api.trade.mapper.OrderMapper;
import com.wayn.domain.api.trade.service.IOrderGoodsService;
import com.wayn.domain.fulfillment.service.impl.FulfillmentNotifyServiceImpl;
import com.wayn.domain.fulfillment.service.impl.PackageEntitlementIssueServiceImpl;
import com.wayn.domain.fulfillment.service.impl.ReservationLifecycleServiceImpl;
import com.wayn.domain.fulfillment.service.impl.ReservationServiceImpl;
import com.wayn.domain.fulfillment.service.impl.SlotReconciliationServiceImpl;
import com.wayn.domain.fulfillment.service.impl.WaitlistServiceImpl;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.statemachine.ReservationStateMachine;
import com.wayn.domain.fulfillment.support.SlotReservationRateLimiter;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.util.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 7.3 核心证据 2：三大典型生产故障注入与自愈演练测试。
 *
 * <ul>
 *   <li><b>故障 1（MQ 重复投递 / 人工重投）</b>：验证发券不重复、已取消/退款预约不发脏提醒、候补不重复锁位；</li>
 *   <li><b>故障 2（MQ 宕机/投递异常）</b>：验证业务先落本地 Outbox 表不丢消息，MQ 宕机记录重试，恢复后 Relay 自动补发并完成候补转正；</li>
 *   <li><b>故障 3（Redis 宕机/未预热 + 数据漂移）</b>：验证自动平滑降级到 MySQL 条件更新且零超卖，恢复后对账任务自动校准 DB 与 Redis 快照。</li>
 * </ul>
 */
class FulfillmentFaultInjectionTest {

    @BeforeAll
    static void initMybatisMetadata() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopPackageEntitlement.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopReservation.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopStoreSlot.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopWaitlistRecord.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopSlotReconcileLog.class);
    }

    // ==================== 故障 1：MQ 重复投递 / 后台人工重投幂等演练 ====================

    @Test
    void fault1_duplicateMessageDeliveryIdempotency() throws Exception {
        // --- 1a: 同一支付成功发券消息并发重投 20 次 -> 唯一键 (orderGoodsId, itemSeq) 兜底，严格发 2 张券 ---
        Order order = new Order();
        order.setId(1001L);
        order.setOrderSn("ORD20261201001");
        order.setUserId(88L);

        OrderGoods og = new OrderGoods();
        og.setId(2001L);
        og.setOrderId(1001L);
        og.setGoodsId(3001L);
        og.setGoodsName("双人招牌套餐");
        og.setNumber(2);

        Goods goods = new Goods();
        goods.setId(3001L);
        goods.setName("双人招牌套餐");
        goods.setFulfillmentType(1);
        goods.setValidDays(30);

        OrderMapper orderMapper = mock(OrderMapper.class);
        when(orderMapper.selectById(1001L)).thenReturn(order);
        IOrderGoodsService orderGoodsService = mock(IOrderGoodsService.class);
        when(orderGoodsService.list(ArgumentMatchers.<com.baomidou.mybatisplus.core.conditions.Wrapper<OrderGoods>>any()))
                .thenReturn(List.of(og));
        IGoodsService goodsService = mock(IGoodsService.class);
        when(goodsService.listByIds(anyList())).thenReturn(List.of(goods));

        Map<String, ShopPackageEntitlement> uniqueEntitlementTable = new ConcurrentHashMap<>();
        ShopPackageEntitlementMapper entMapper = mock(ShopPackageEntitlementMapper.class);
        when(entMapper.selectOne(any())).thenReturn(null); // 故意跳过前置查询，直接压测唯一键并发冲突兜底
        when(entMapper.insert(any(ShopPackageEntitlement.class))).thenAnswer(inv -> {
            ShopPackageEntitlement e = inv.getArgument(0);
            String uk = e.getOrderGoodsId() + ":" + e.getItemSeq();
            if (uniqueEntitlementTable.putIfAbsent(uk, e) != null) {
                throw new DuplicateKeyException("Duplicate entry for uk_order_goods_seq: " + uk);
            }
            return 1;
        });

        PackageEntitlementIssueServiceImpl issueService = new PackageEntitlementIssueServiceImpl(
                orderMapper, orderGoodsService, goodsService, entMapper);

        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(20);
        AtomicInteger totalReturnedIssued = new AtomicInteger();
        for (int i = 0; i < 20; i++) {
            pool.submit(() -> {
                awaitQuietly(start);
                try {
                    totalReturnedIssued.addAndGet(issueService.issueForPaidOrder(1001L));
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(2, uniqueEntitlementTable.size(), "20 次并发重复投递发券消息仅允许落库 2 张套餐权益");
        assertEquals(2, totalReturnedIssued.get());

        // --- 1b: 已取消 / 退款中预约收到延迟提醒或人工重投 -> 状态回查拦截，0 条脏提醒 ---
        ShopReservation canceledRsv = new ShopReservation();
        canceledRsv.setId(501L);
        canceledRsv.setEntitlementId(701L);
        canceledRsv.setStatus(ReservationStatusEnum.CANCELED.getCode());

        ShopReservation refundingRsv = new ShopReservation();
        refundingRsv.setId(502L);
        refundingRsv.setEntitlementId(702L);
        refundingRsv.setStatus(ReservationStatusEnum.RESERVED.getCode());

        ShopPackageEntitlement refundingEnt = new ShopPackageEntitlement();
        refundingEnt.setId(702L);
        refundingEnt.setStatus(EntitlementStatusEnum.REFUNDING.getCode());

        ShopReservationMapper notifyRsvMapper = mock(ShopReservationMapper.class);
        when(notifyRsvMapper.selectById(501L)).thenReturn(canceledRsv);
        when(notifyRsvMapper.selectById(502L)).thenReturn(refundingRsv);
        ShopPackageEntitlementMapper notifyEntMapper = mock(ShopPackageEntitlementMapper.class);
        when(notifyEntMapper.selectById(702L)).thenReturn(refundingEnt);

        FulfillmentNotifyServiceImpl notifyService = new FulfillmentNotifyServiceImpl(notifyRsvMapper, notifyEntMapper);
        assertFalse(notifyService.processNotification(
                "{\"reservationId\":501,\"userId\":88,\"eventType\":\"RESERVATION_PRE_REMIND\"}"),
                "已取消预约重投临近到店提醒必须被拦截");
        assertFalse(notifyService.processNotification(
                "{\"reservationId\":502,\"userId\":88,\"eventType\":\"RESERVATION_WAITLIST_PROMOTED\"}"),
                "退款中权益对应的候补转正提醒必须被拦截");

        // --- 1c: 同一释放事件重投 5 次候补转正 -> 仅转正 1 人，第 2 人安全原序放回 ZSet ---
        WaitlistWorld wlWorld = new WaitlistWorld(10, 9); // total=10, booked=9 -> 仅 1 个空位
        wlWorld.addWaiter(11L, 711L, 1001L, 1000L);
        wlWorld.addWaiter(12L, 712L, 1002L, 2000L);

        List<Long> promotedIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Long promoted = wlWorld.waitlistService.promoteNextForSlot(500L);
            if (promoted != null) {
                promotedIds.add(promoted);
            }
        }

        assertEquals(1, promotedIds.size(), "1 个空位被重复投递 5 次候补转正消息，仅允许转正 1 位顾客");
        assertEquals(10, wlWorld.bookedCount.get(), "booked_count 必须封顶在 10，绝不超卖");
        assertEquals(WaitlistStatusEnum.PROMOTED.getCode(), wlWorld.waitlists.get(11L).getStatus());
        assertEquals(WaitlistStatusEnum.WAITING.getCode(), wlWorld.waitlists.get(12L).getStatus());
        assertEquals(1, wlWorld.zset.size(), "第 2 位候补在名额抢完后必须按原时间戳放回 ZSet 队首");
        assertEquals("12", wlWorld.zset.first().member());

        System.out.printf(
                "[FAULT-1] Duplicate Delivery Idempotency PASSED | issued=%d/20-deliveries staleNotifyBlocked=2/2 waitlistPromoted=%d/5-deliveries%n",
                uniqueEntitlementTable.size(), promotedIds.size());
    }

    // ==================== 故障 2：MQ 宕机/投递异常 -> Outbox 落库重试 -> 恢复后 Relay 自动转正 ====================

    @Test
    void fault2_mqOutageOutboxRelayAndRecovery() {
        // 准备场景：时段已满(10/10)，顾客 A 持有预约(900)，顾客 B 在候补队列第 1 位(waitlistId=11)
        WaitlistWorld wlWorld = new WaitlistWorld(10, 10);
        wlWorld.addWaiter(11L, 711L, 1001L, 1000L);

        // 模拟本地 Outbox 消息表与 MQ 连通状态
        List<FakeOutboxRow> outboxTable = new ArrayList<>();
        AtomicBoolean mqOnline = new AtomicBoolean(false); // 注入故障：RabbitMQ 宕机

        ShopReservation cancelTarget = new ShopReservation();
        cancelTarget.setId(900L);
        cancelTarget.setReservationNo("RSV900");
        cancelTarget.setEntitlementId(700L);
        cancelTarget.setUserId(100L);
        cancelTarget.setStoreId(1L);
        cancelTarget.setSlotId(500L);
        cancelTarget.setSlotDate(LocalDate.now().plusDays(1));
        cancelTarget.setSlotStartTime(LocalTime.of(19, 0));
        cancelTarget.setSlotEndTime(LocalTime.of(20, 30));
        cancelTarget.setStatus(ReservationStatusEnum.RESERVED.getCode());

        ShopPackageEntitlement cancelEnt = new ShopPackageEntitlement();
        cancelEnt.setId(700L);
        cancelEnt.setUserId(100L);
        cancelEnt.setCancelDeadlineMinutes(120);
        cancelEnt.setStatus(EntitlementStatusEnum.RESERVED.getCode());

        ShopReservationMapper rsvMapper = mock(ShopReservationMapper.class);
        when(rsvMapper.selectById(900L)).thenReturn(cancelTarget);
        when(rsvMapper.update(any(), any())).thenAnswer(inv -> {
            if (!ReservationStatusEnum.RESERVED.getCode().equals(cancelTarget.getStatus())) {
                return 0;
            }
            cancelTarget.setStatus(ReservationStatusEnum.CANCELED.getCode());
            return 1;
        });

        ShopPackageEntitlementMapper entMapper = mock(ShopPackageEntitlementMapper.class);
        when(entMapper.selectById(700L)).thenReturn(cancelEnt);
        when(entMapper.update(any(), any())).thenAnswer(inv -> {
            cancelEnt.setStatus(EntitlementStatusEnum.UNUSED.getCode());
            return 1;
        });

        ShopStoreSlotMapper slotMapper = mock(ShopStoreSlotMapper.class);
        when(slotMapper.selectById(500L)).thenAnswer(inv -> wlWorld.currentSlotSnapshot());
        when(slotMapper.tryReleaseSlot(500L)).thenAnswer(inv -> {
            wlWorld.bookedCount.decrementAndGet();
            return 1;
        });

        IFulfillmentOutboxPublisher outboxPublisher = (msgKey, topic, bizId, exchange, routingKey, payload, delayMs) -> {
            FakeOutboxRow row = new FakeOutboxRow(msgKey, topic, payload);
            outboxTable.add(row);
        };

        RedisLock lock = createInMemoryLock(new ConcurrentHashMap<>());
        ReservationLifecycleServiceImpl lifecycleService = new ReservationLifecycleServiceImpl(
                rsvMapper, entMapper, slotMapper, new ReservationStateMachine(), new EntitlementStateMachine(),
                lock, mock(StoreCacheSyncSupport.class),
                providerOf(outboxPublisher), null);

        // Step 1: MQ 宕机期间，顾客 A 取消预约 -> 业务完全不受 MQ 影响，事务内落库 Outbox 消息
        lifecycleService.cancelReservationByUser(100L, 900L, "临时有事");
        assertEquals(ReservationStatusEnum.CANCELED.getCode(), cancelTarget.getStatus());
        assertEquals(9, wlWorld.bookedCount.get(), "取消预约后名额已释放至 9/10");
        assertEquals(2, outboxTable.size(), "事务内应落库 2 条 Outbox 消息（取消通知 + 候补转正）");

        // Step 2: MQ 仍处于宕机态，执行 Outbox Relay -> 投递抛出异常，记录 RETRY 与失败次数
        int deliveredWhileDown = runOutboxRelay(outboxTable, mqOnline, wlWorld);
        assertEquals(0, deliveredWhileDown);
        assertTrue(outboxTable.stream().allMatch(r -> "RETRY".equals(r.status) && r.retryCount == 1));
        assertEquals(WaitlistStatusEnum.WAITING.getCode(), wlWorld.waitlists.get(11L).getStatus(),
                "MQ 宕机期间候补尚未被消费转正");

        // Step 3: RabbitMQ 恢复在线，执行 Outbox Relay 补发 -> 候补转正消息自动投递并完成顺延锁位
        mqOnline.set(true);
        int deliveredAfterRecovery = runOutboxRelay(outboxTable, mqOnline, wlWorld);
        assertEquals(2, deliveredAfterRecovery);
        assertTrue(outboxTable.stream().allMatch(r -> "SENT".equals(r.status)));
        assertEquals(WaitlistStatusEnum.PROMOTED.getCode(), wlWorld.waitlists.get(11L).getStatus(),
                "MQ 恢复后 Outbox 自动补发，顾客 B 自动候补转正成功");
        assertEquals(10, wlWorld.bookedCount.get(), "候补转正后时段名额自动重新占满 10/10");
        assertNotNull(wlWorld.waitlists.get(11L).getPromotedReservationId());

        System.out.printf(
                "[FAULT-2] MQ Outage & Outbox Recovery PASSED | outboxRows=%d retriedWhileDown=2 recoveredAndPromotedRsvId=%d%n",
                outboxTable.size(), wlWorld.waitlists.get(11L).getPromotedReservationId());
    }

    // ==================== 故障 3：Redis 宕机/未预热平滑降级 -> 恢复后对账自动校准 ====================

    @Test
    void fault3_redisOutageGracefulDegradationAndReconcileSelfHealing() throws Exception {
        final int capacity = 10;
        final int concurrentUsers = 80;
        AtomicInteger dbBooked = new AtomicInteger(0);
        Map<Long, AtomicBoolean> entUnused = new ConcurrentHashMap<>();
        for (long i = 1; i <= concurrentUsers; i++) {
            entUnused.put(i, new AtomicBoolean(true));
        }

        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城旗舰店");
        store.setStatus(1);
        store.setDelFlag(false);

        LocalDate tomorrow = LocalDate.now().plusDays(1);
        ShopPackageEntitlementMapper entMapper = mock(ShopPackageEntitlementMapper.class);
        when(entMapper.selectById(anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(0);
            AtomicBoolean unused = entUnused.get(id);
            if (unused == null) {
                return null;
            }
            ShopPackageEntitlement e = new ShopPackageEntitlement();
            e.setId(id);
            e.setUserId(id);
            e.setGoodsName("双人招牌套餐");
            e.setStatus(unused.get() ? EntitlementStatusEnum.UNUSED.getCode() : EntitlementStatusEnum.RESERVED.getCode());
            e.setExpireTime(new Date(System.currentTimeMillis() + 86400_000L * 10));
            return e;
        });
        when(entMapper.update(any(), any())).thenAnswer(inv -> {
            Object wrapper = inv.getArgument(1);
            Long id = extractLongFromWrapper(wrapper, entUnused.keySet());
            return id != null && entUnused.get(id).compareAndSet(true, false) ? 1 : 0;
        });

        ShopStoreMapper storeMapper = mock(ShopStoreMapper.class);
        when(storeMapper.selectOne(any())).thenReturn(store);

        Object dbLock = new Object();
        ShopStoreSlotMapper slotMapper = mock(ShopStoreSlotMapper.class);
        when(slotMapper.selectById(500L)).thenAnswer(inv -> buildSlot(500L, 1L, tomorrow, capacity, dbBooked.get()));
        when(slotMapper.tryBookSlot(500L)).thenAnswer(inv -> {
            synchronized (dbLock) {
                if (dbBooked.get() < capacity) {
                    dbBooked.incrementAndGet();
                    return 1;
                }
                return 0;
            }
        });

        AtomicLong rsvSeq = new AtomicLong(1000L);
        List<ShopReservation> persistedReservations = java.util.Collections.synchronizedList(new ArrayList<>());
        ShopReservationMapper rsvMapper = mock(ShopReservationMapper.class);
        when(rsvMapper.insert(any(ShopReservation.class))).thenAnswer(inv -> {
            ShopReservation r = inv.getArgument(0);
            r.setId(rsvSeq.incrementAndGet());
            persistedReservations.add(r);
            return 1;
        });

        // 注入故障：Redis 宕机（Lua 抛出连接异常）
        RedisCache failingRedis = mock(RedisCache.class);
        when(failingRedis.luaReserveSlot(anyString(), anyString(), anyString(), anyInt()))
                .thenThrow(new RuntimeException("Simulated Redis connection refused"));

        SlotReservationRateLimiter rateLimiter = mock(SlotReservationRateLimiter.class);
        when(rateLimiter.allowReserve(anyLong(), anyLong())).thenReturn(true);

        ReservationServiceImpl bookingService = new ReservationServiceImpl(
                entMapper, storeMapper, slotMapper, rsvMapper,
                new EntitlementStateMachine(), rateLimiter, failingRedis,
                mock(StoreCacheSyncSupport.class), providerOf(null), null);

        // Step 1: 80 线程在 Redis 宕机时发起 V2 预约 -> 自动降级 V2_FALLBACK_MYSQL 且严格零超卖
        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(concurrentUsers);
        AtomicInteger fallbackSuccess = new AtomicInteger();

        for (int i = 1; i <= concurrentUsers; i++) {
            final long uid = i;
            pool.submit(() -> {
                awaitQuietly(start);
                try {
                    ReservationCreateReqVO req = new ReservationCreateReqVO();
                    req.setEntitlementId(uid);
                    req.setStoreId(1L);
                    req.setSlotId(500L);
                    req.setMode(ReservationServiceImpl.MODE_V2_REDIS_LUA);
                    ReservationResVO res = bookingService.createReservation(uid, req);
                    if (ReservationServiceImpl.MODE_V2_FALLBACK_MYSQL.equals(res.getModeUsed())) {
                        fallbackSuccess.incrementAndGet();
                    }
                } catch (BusinessException ignored) {
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(15, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(capacity, fallbackSuccess.get(), "Redis 宕机平滑降级 MySQL，成功预约数必须严格等于 10");
        assertEquals(capacity, dbBooked.get());
        assertEquals(capacity, persistedReservations.size());

        // Step 2: 模拟故障恢复后出现 DB 计数漂移（booked=8 vs 10 条有效预约）与 Redis 脏快照（remain=99）
        ShopStoreSlot driftedSlot = buildSlot(500L, 1L, tomorrow, capacity, 8);
        ConcurrentHashMap<String, Object> recoveredRedisMap = new ConcurrentHashMap<>();
        recoveredRedisMap.put(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(500L), 99);

        ShopStoreSlotMapper reconcileSlotMapper = mock(ShopStoreSlotMapper.class);
        when(reconcileSlotMapper.selectList(any())).thenReturn(List.of(driftedSlot));
        when(reconcileSlotMapper.update(any(), any())).thenReturn(1);

        ShopReservationMapper reconcileRsvMapper = mock(ShopReservationMapper.class);
        when(reconcileRsvMapper.selectList(any())).thenReturn(persistedReservations);

        List<ShopSlotReconcileLog> auditLogs = new ArrayList<>();
        ShopSlotReconcileLogMapper logMapper = mock(ShopSlotReconcileLogMapper.class);
        when(logMapper.insert(any(ShopSlotReconcileLog.class))).thenAnswer(inv -> {
            auditLogs.add(inv.getArgument(0));
            return 1;
        });

        RedisCache recoveredRedis = mock(RedisCache.class);
        when(recoveredRedis.pipelineGetObjects(anyList())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(0);
            List<Object> vals = new ArrayList<>();
            for (String k : keys) {
                vals.add(recoveredRedisMap.get(k));
            }
            return vals;
        });
        StoreCacheSyncSupport recoveredSync = mock(StoreCacheSyncSupport.class);
        org.mockito.Mockito.doAnswer(inv -> {
            ShopStoreSlot s = inv.getArgument(0);
            recoveredRedisMap.put(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(s.getId()), s.remainCapacity());
            return null;
        }).when(recoveredSync).syncSlotRemainCounter(any(ShopStoreSlot.class));

        SlotReconciliationServiceImpl reconcileService = new SlotReconciliationServiceImpl(
                reconcileSlotMapper, reconcileRsvMapper, logMapper, recoveredRedis, recoveredSync);

        // 先跑 DB 内部对账：修复 bookedCount 8 -> 10，并同步刷新 Redis 99 -> 0
        SlotReconcileSummaryResVO dbSummary = reconcileService.reconcileDbBookedCounts(7, true);
        assertEquals(1, dbSummary.getMismatchCount());
        assertEquals(1, dbSummary.getRepairedCount());
        assertEquals(10, driftedSlot.getBookedCount());
        assertEquals(0, recoveredRedisMap.get(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(500L)));

        // 再模拟一次纯 Redis 漂移（remain 被误改为 5），校准任务自动修回 0
        recoveredRedisMap.put(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(500L), 5);
        SlotReconcileSummaryResVO redisSummary = reconcileService.calibrateRedisSlotRemains(7, true);
        assertEquals(1, redisSummary.getMismatchCount());
        assertEquals(1, redisSummary.getRepairedCount());
        assertEquals(0, recoveredRedisMap.get(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(500L)));
        assertEquals(2, auditLogs.size(), "DB 与 Redis 两次漂移修复均应留存审计日志");

        System.out.printf(
                "[FAULT-3] Redis Outage Degradation & Reconcile Self-Healing PASSED | degradedBooked=%d/%d dbRepaired=%d redisRepaired=%d auditLogs=%d%n",
                fallbackSuccess.get(), capacity, dbSummary.getRepairedCount(), redisSummary.getRepairedCount(), auditLogs.size());
    }

    // ==================== 辅助模拟环境 ====================

    private int runOutboxRelay(List<FakeOutboxRow> outboxTable, AtomicBoolean mqOnline, WaitlistWorld wlWorld) {
        int delivered = 0;
        for (FakeOutboxRow row : outboxTable) {
            if ("SENT".equals(row.status)) {
                continue;
            }
            if (!mqOnline.get()) {
                row.retryCount++;
                row.status = "RETRY";
                row.lastError = "AmqpConnectException: Connection refused";
                continue;
            }
            if (LocalMessageTopics.RESERVATION_WAITLIST_PROMOTE.equals(row.topic)) {
                JSONObject obj = JSON.parseObject(row.payload);
                wlWorld.waitlistService.promoteNextForSlot(obj.getLong("slotId"));
            }
            row.status = "SENT";
            delivered++;
        }
        return delivered;
    }

    private static class FakeOutboxRow {
        final String msgKey;
        final String topic;
        final String payload;
        String status = "NEW";
        int retryCount = 0;
        String lastError;

        FakeOutboxRow(String msgKey, String topic, String payload) {
            this.msgKey = msgKey;
            this.topic = topic;
            this.payload = payload;
        }
    }

    private record ZMember(String member, double score) {
    }

    private static class WaitlistWorld {
        final int capacity;
        final AtomicInteger bookedCount;
        final Map<Long, ShopWaitlistRecord> waitlists = new ConcurrentHashMap<>();
        final Map<Long, ShopPackageEntitlement> entitlements = new ConcurrentHashMap<>();
        final TreeSet<ZMember> zset = new TreeSet<>(
                Comparator.comparingDouble(ZMember::score).thenComparing(ZMember::member));
        final WaitlistServiceImpl waitlistService;

        WaitlistWorld(int capacity, int initialBooked) {
            this.capacity = capacity;
            this.bookedCount = new AtomicInteger(initialBooked);

            ShopWaitlistRecordMapper wlMapper = mock(ShopWaitlistRecordMapper.class);
            when(wlMapper.selectById(anyLong())).thenAnswer(inv -> waitlists.get(inv.getArgument(0)));
            when(wlMapper.update(any(), any())).thenAnswer(inv -> {
                Object wrapper = inv.getArgument(1);
                Long wlId = extractLongFromWrapper(wrapper, waitlists.keySet());
                ShopWaitlistRecord rec = wlId == null ? null : waitlists.get(wlId);
                if (rec == null) {
                    return 0;
                }
                String text = extractValuesText(wrapper);
                if (text.contains(WaitlistStatusEnum.PROMOTED.getCode())) {
                    rec.setStatus(WaitlistStatusEnum.PROMOTED.getCode());
                    // 提取转正预约单 ID（> 10000）
                    if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw) {
                        for (Object v : aw.getParamNameValuePairs().values()) {
                            if (v instanceof Long l && l >= 10000L) {
                                rec.setPromotedReservationId(l);
                            }
                        }
                    }
                    return 1;
                }
                return 0;
            });

            ShopPackageEntitlementMapper entMapper = mock(ShopPackageEntitlementMapper.class);
            when(entMapper.selectById(anyLong())).thenAnswer(inv -> entitlements.get(inv.getArgument(0)));
            when(entMapper.update(any(), any())).thenAnswer(inv -> {
                Long entId = extractLongFromWrapper(inv.getArgument(1), entitlements.keySet());
                ShopPackageEntitlement e = entId == null ? null : entitlements.get(entId);
                if (e != null && EntitlementStatusEnum.WAITLISTED.getCode().equals(e.getStatus())) {
                    e.setStatus(EntitlementStatusEnum.RESERVED.getCode());
                    return 1;
                }
                return 0;
            });

            ShopStoreSlotMapper slotMapper = mock(ShopStoreSlotMapper.class);
            when(slotMapper.selectById(500L)).thenAnswer(inv -> currentSlotSnapshot());
            when(slotMapper.tryBookSlot(500L)).thenAnswer(inv -> {
                if (bookedCount.get() < capacity) {
                    bookedCount.incrementAndGet();
                    return 1;
                }
                return 0;
            });

            AtomicLong rsvIdSeq = new AtomicLong(10000L);
            ShopReservationMapper rsvMapper = mock(ShopReservationMapper.class);
            when(rsvMapper.insert(any(ShopReservation.class))).thenAnswer(inv -> {
                ShopReservation r = inv.getArgument(0);
                r.setId(rsvIdSeq.incrementAndGet());
                return 1;
            });

            RedisCache redisCache = mock(RedisCache.class);
            when(redisCache.luaPopMinWaitlist(anyString())).thenAnswer(inv -> {
                synchronized (zset) {
                    ZMember first = zset.pollFirst();
                    return first == null ? null : first.member();
                }
            });
            when(redisCache.zAddIfAbsent(anyString(), any(), anyDouble())).thenAnswer(inv -> {
                Object rawMember = inv.getArgument(1);
                String member = String.valueOf(rawMember);
                double score = inv.getArgument(2);
                synchronized (zset) {
                    zset.add(new ZMember(member, score));
                }
                return true;
            });

            RedisLock lock = createInMemoryLock(new ConcurrentHashMap<>());
            this.waitlistService = new WaitlistServiceImpl(
                    wlMapper, entMapper, mock(ShopStoreMapper.class), slotMapper, rsvMapper,
                    new EntitlementStateMachine(), redisCache, lock,
                    mock(StoreCacheSyncSupport.class), providerOf(null), null);
        }

        void addWaiter(Long waitlistId, Long entId, Long userId, long joinMillis) {
            ShopWaitlistRecord rec = new ShopWaitlistRecord();
            rec.setId(waitlistId);
            rec.setEntitlementId(entId);
            rec.setUserId(userId);
            rec.setStoreId(1L);
            rec.setSlotId(500L);
            rec.setStatus(WaitlistStatusEnum.WAITING.getCode());
            rec.setJoinTimeMillis(joinMillis);
            waitlists.put(waitlistId, rec);

            ShopPackageEntitlement ent = new ShopPackageEntitlement();
            ent.setId(entId);
            ent.setUserId(userId);
            ent.setStatus(EntitlementStatusEnum.WAITLISTED.getCode());
            ent.setExpireTime(new Date(System.currentTimeMillis() + 86400_000L * 10));
            entitlements.put(entId, ent);

            zset.add(new ZMember(String.valueOf(waitlistId), joinMillis));
        }

        ShopStoreSlot currentSlotSnapshot() {
            return buildSlot(500L, 1L, LocalDate.now().plusDays(1), capacity, bookedCount.get());
        }
    }

    private static ShopStoreSlot buildSlot(Long id, Long storeId, LocalDate date, int capacity, int booked) {
        ShopStoreSlot s = new ShopStoreSlot();
        s.setId(id);
        s.setStoreId(storeId);
        s.setSlotDate(date);
        s.setStartTime(LocalTime.of(19, 0));
        s.setEndTime(LocalTime.of(20, 30));
        s.setTotalCapacity(capacity);
        s.setBookedCount(booked);
        s.setStatus(1);
        return s;
    }

    private static RedisLock createInMemoryLock(ConcurrentHashMap<String, ReentrantLock> table) {
        RedisLock lock = mock(RedisLock.class);
        when(lock.tryLock(anyString(), anyLong(), anyLong(), any(TimeUnit.class))).thenAnswer(inv -> {
            ReentrantLock rl = table.computeIfAbsent(inv.getArgument(0), k -> new ReentrantLock());
            return rl.tryLock(inv.getArgument(1), inv.getArgument(3));
        });
        org.mockito.Mockito.doAnswer(inv -> {
            ReentrantLock rl = table.get(inv.getArgument(0));
            if (rl != null && rl.isHeldByCurrentThread()) {
                rl.unlock();
            }
            return null;
        }).when(lock).unLock(anyString());
        return lock;
    }

    private static <T> org.springframework.beans.factory.ObjectProvider<T> providerOf(T instance) {
        return new org.springframework.beans.factory.ObjectProvider<>() {
            @Override
            public T getObject(Object... args) {
                return instance;
            }

            @Override
            public T getIfAvailable() {
                return instance;
            }

            @Override
            public T getIfUnique() {
                return instance;
            }

            @Override
            public T getObject() {
                return instance;
            }
        };
    }

    private static Long extractLongFromWrapper(Object wrapper, Set<Long> knownIds) {
        if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw) {
            aw.getSqlSegment();
            for (Object val : aw.getParamNameValuePairs().values()) {
                if (val instanceof Long l && knownIds.contains(l)) {
                    return l;
                }
            }
        }
        return null;
    }

    private static String extractValuesText(Object wrapper) {
        if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw) {
            aw.getSqlSegment();
            return String.valueOf(aw.getParamNameValuePairs().values());
        }
        return "";
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
