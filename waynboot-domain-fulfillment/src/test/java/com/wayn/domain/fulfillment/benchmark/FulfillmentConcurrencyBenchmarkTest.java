package com.wayn.domain.fulfillment.benchmark;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.CacheGuardClient;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopVerificationFlow;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopVerificationFlowMapper;
import com.wayn.domain.api.fulfillment.request.ReservationCreateReqVO;
import com.wayn.domain.api.fulfillment.request.VerifyCodeReqVO;
import com.wayn.domain.api.fulfillment.response.ReservationResVO;
import com.wayn.domain.api.fulfillment.response.StoreSlotsDetailResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.api.trade.entity.Order;
import com.wayn.domain.api.trade.mapper.OrderMapper;
import com.wayn.domain.fulfillment.service.impl.ClerkVerificationServiceImpl;
import com.wayn.domain.fulfillment.service.impl.PackageRefundGuardServiceImpl;
import com.wayn.domain.fulfillment.service.impl.ReservationLifecycleServiceImpl;
import com.wayn.domain.fulfillment.service.impl.ReservationServiceImpl;
import com.wayn.domain.fulfillment.service.impl.StoreBrowseServiceImpl;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.statemachine.ReservationStateMachine;
import com.wayn.domain.fulfillment.support.SlotReservationRateLimiter;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.util.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Phase 7.2 核心证据 1：并发压测对比与高并发冲突防资损自动化验收测试。
 *
 * <ul>
 *   <li><b>实验 A（读缓存压测）</b>：对比无缓存 vs 动静分离缓存（含逻辑过期防击穿 + 布隆/空值防穿透），采集 QPS / P95 / P99 与 MySQL 回源降幅；</li>
 *   <li><b>实验 B（并发预约压测）</b>：20 名额 vs 300 并发独立权益抢约，对比 V1 MySQL CAS 与 V2 Redis Lua 原子预扣的零超卖、DB 写锁降幅与 P99 耗时；</li>
 *   <li><b>实验 C（高并发冲突压测）</b>：100 线程重复扫码核销、并发「取消 vs 核销」、并发「退款 vs 核销」、50 线程重复取消释位幂等。</li>
 * </ul>
 */
class FulfillmentConcurrencyBenchmarkTest {

    @BeforeAll
    static void initMybatisMetadata() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopPackageEntitlement.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopReservation.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopStoreSlot.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopStore.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), Order.class);
    }

    // ==================== 实验 A：读缓存压测（无缓存 vs 动静分离缓存 + 防穿透/防击穿） ====================

    @Test
    void experimentA_readCacheVsNoCacheAndPenetrationBreakdown() throws Exception {
        final int concurrency = 32;
        final int validRequests = 640;
        final int penetrationRequests = 100;
        final long simulatedDbNanos = TimeUnit.MILLISECONDS.toNanos(8);
        final LocalDate targetDate = LocalDate.now().plusDays(1);

        ShopStore hotStore = new ShopStore();
        hotStore.setId(1L);
        hotStore.setName("万象城旗舰店");
        hotStore.setStatus(1);
        hotStore.setDelFlag(false);

        List<ShopStoreSlot> dbSlots = List.of(
                buildSlot(101L, 1L, targetDate, LocalTime.of(18, 0), LocalTime.of(19, 30), 20, 12),
                buildSlot(102L, 1L, targetDate, LocalTime.of(19, 30), LocalTime.of(21, 0), 20, 18),
                buildSlot(103L, 1L, targetDate, LocalTime.of(21, 0), LocalTime.of(22, 30), 20, 5)
        );

        // --- A1: 无缓存基准（每次直接查 DB 门店 + 时段列表） ---
        AtomicInteger noCacheDbHits = new AtomicInteger();
        BenchmarkStats noCacheStats = runConcurrentBenchmark(concurrency, validRequests, i -> {
            noCacheDbHits.incrementAndGet();
            LockSupport.parkNanos(simulatedDbNanos); // 模拟 MySQL 门店档案 + 分时段查询
            assertEquals(3, dbSlots.size());
        });

        // --- A2: 动静分离缓存（布隆防穿透 + 互斥锁防门店击穿 + 逻辑过期异步重建防时段击穿 + Pipeline 读余量） ---
        ConcurrentHashMap<String, Object> fakeRedis = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, ReentrantLock> lockTable = new ConcurrentHashMap<>();
        Set<String> validBloomIds = Set.of("1");

        org.mockito.MockSettings stubOnly = org.mockito.Mockito.withSettings().stubOnly();
        RedisCache redisCache = mock(RedisCache.class, stubOnly);
        when(redisCache.getCacheObject(anyString())).thenAnswer(inv -> fakeRedis.get(inv.getArgument(0)));
        org.mockito.Mockito.doAnswer(inv -> {
            fakeRedis.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(redisCache).setCacheObject(anyString(), any(), anyInt());
        when(redisCache.pipelineGetObjects(anyList())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(0);
            List<Object> vals = new ArrayList<>(keys.size());
            for (String k : keys) {
                vals.add(fakeRedis.get(k));
            }
            return vals;
        });
        when(redisCache.pfAdd(anyString(), any())).thenReturn(1L);
        when(redisCache.pfCount(any(String[].class))).thenReturn(240L);

        // 预热动态余量计数器（动静分离的“动”部分）
        fakeRedis.put(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(101L), 8);
        fakeRedis.put(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(102L), 2);
        fakeRedis.put(RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(103L), 15);

        RedisLock redisLock = createInMemoryRedisLock(lockTable);

        @SuppressWarnings("unchecked")
        RBloomFilter<String> bloomFilter = mock(RBloomFilter.class, stubOnly);
        when(bloomFilter.isExists()).thenReturn(true);
        when(bloomFilter.contains(anyString())).thenAnswer(inv -> validBloomIds.contains(inv.getArgument(0)));
        RedissonClient redissonClient = mock(RedissonClient.class, stubOnly);
        when(redissonClient.<String>getBloomFilter(anyString())).thenReturn(bloomFilter);

        CacheGuardClient cacheGuardClient = new CacheGuardClient(redisCache, redisLock, redissonClient);

        AtomicInteger cachedStoreDbHits = new AtomicInteger();
        AtomicInteger cachedSlotDbHits = new AtomicInteger();

        ShopStoreMapper storeMapper = mock(ShopStoreMapper.class, stubOnly);
        when(storeMapper.selectOne(any())).thenAnswer(inv -> {
            cachedStoreDbHits.incrementAndGet();
            LockSupport.parkNanos(simulatedDbNanos);
            return hotStore;
        });

        ShopStoreSlotMapper slotMapper = mock(ShopStoreSlotMapper.class, stubOnly);
        when(slotMapper.selectList(any())).thenAnswer(inv -> {
            cachedSlotDbHits.incrementAndGet();
            LockSupport.parkNanos(simulatedDbNanos);
            return dbSlots;
        });

        StoreBrowseServiceImpl browseService = new StoreBrowseServiceImpl(
                storeMapper, slotMapper, mock(ShopPackageEntitlementMapper.class),
                redisCache, cacheGuardClient, mock(StoreCacheSyncSupport.class));

        // 1) 冷缓存击穿测试：32 线程同时打冷缓存，验证互斥锁+逻辑过期防击穿（回源 DB 总次数 <= 4）
        runConcurrentBenchmark(concurrency, concurrency, i -> {
            StoreSlotsDetailResVO vo = browseService.getStoreSlots(1L, targetDate, "cold-" + i);
            assertNotNull(vo);
            assertEquals(3, vo.getSlots().size());
        });
        int breakdownDbHits = cachedStoreDbHits.get() + cachedSlotDbHits.get();

        // 2) 稳态动静分离读缓存压测：640 次并发查询对比无缓存直连 DB
        BenchmarkStats cachedStats = runConcurrentBenchmark(concurrency, validRequests, i -> {
            StoreSlotsDetailResVO vo = browseService.getStoreSlots(1L, targetDate, "user-" + i);
            assertNotNull(vo);
            assertEquals(3, vo.getSlots().size());
            assertEquals(8, vo.getSlots().get(0).getRemainCapacity());
        });

        int dbHitsBeforePenetration = cachedStoreDbHits.get() + cachedSlotDbHits.get();

        // 3) 100 并发恶意非法 storeId 穿透压测（验证布隆过滤器 100% 拦截，0 次穿透打库）
        AtomicInteger blockedByBloom = new AtomicInteger();
        runConcurrentBenchmark(16, penetrationRequests, i -> {
            long invalidStoreId = 900000L + i;
            try {
                browseService.getStoreSlots(invalidStoreId, targetDate, "attacker-" + i);
            } catch (BusinessException expected) {
                blockedByBloom.incrementAndGet();
            }
        });

        int dbHitsAfterPenetration = cachedStoreDbHits.get() + cachedSlotDbHits.get();
        double dbReductionPct = (1.0 - (double) dbHitsBeforePenetration / (noCacheDbHits.get() + concurrency)) * 100.0;

        System.out.printf(
                "[BENCHMARK-A] Read Cache | NoCache: QPS=%.1f avg=%.2fms P95=%.2fms P99=%.2fms dbHits=%d | "
                        + "Cached: QPS=%.1f avg=%.2fms P95=%.2fms P99=%.2fms coldBreakdownDbHits=%d totalDbHits=%d (drop=%.1f%%) | "
                        + "Penetration: blocked=%d/%d extraDbHits=%d%n",
                noCacheStats.qps, noCacheStats.avgMs, noCacheStats.p95Ms, noCacheStats.p99Ms, noCacheDbHits.get(),
                cachedStats.qps, cachedStats.avgMs, cachedStats.p95Ms, cachedStats.p99Ms, breakdownDbHits,
                dbHitsBeforePenetration, dbReductionPct,
                blockedByBloom.get(), penetrationRequests, dbHitsAfterPenetration - dbHitsBeforePenetration);

        assertTrue(breakdownDbHits <= 4, "冷缓存 32 并发击穿压测下 MySQL 回源次数应收敛到极低值，实际=" + breakdownDbHits);
        assertEquals(breakdownDbHits, dbHitsBeforePenetration, "稳态 640 次动静分离缓存查询应 0 次回源 DB");
        assertEquals(penetrationRequests, blockedByBloom.get(), "非法 storeId 必须全部被拦截");
        assertEquals(dbHitsBeforePenetration, dbHitsAfterPenetration, "布隆过滤器防穿透必须保证 0 次非法回源打库");
        assertTrue(cachedStats.avgMs < noCacheStats.avgMs, "动静分离缓存平均延迟应明显优于无缓存直连 DB");
        assertTrue(cachedStats.p95Ms < noCacheStats.p95Ms, "动静分离缓存 P95 延迟应明显优于无缓存直连 DB");
        assertTrue(cachedStats.qps > noCacheStats.qps * 2.0, "动静分离缓存 QPS 应至少达到无缓存的 2 倍以上");
    }

    // ==================== 实验 B：热门时段并发预约压测（V1 MySQL CAS vs V2 Redis Lua） ====================

    @Test
    void experimentB_v1MysqlCasVsV2RedisLuaContention() throws Exception {
        final int capacity = 20;
        final int totalUsers = 300;
        final int threads = 64;
        final long simulatedRowLockNanos = TimeUnit.MILLISECONDS.toNanos(2);

        BookingRunResult v1 = runBookingContentionExperiment(
                ReservationServiceImpl.MODE_V1_MYSQL_CAS, capacity, totalUsers, threads, simulatedRowLockNanos);
        BookingRunResult v2 = runBookingContentionExperiment(
                ReservationServiceImpl.MODE_V2_REDIS_LUA, capacity, totalUsers, threads, simulatedRowLockNanos);

        double dbWriteDropPct = (1.0 - (double) v2.dbBookAttempts / v1.dbBookAttempts) * 100.0;
        System.out.printf(
                "[BENCHMARK-B] Hot Slot (cap=%d, users=%d) | "
                        + "V1_MYSQL_CAS: ok=%d booked=%d dbAttempts=%d avg=%.2fms P95=%.2fms P99=%.2fms QPS=%.1f | "
                        + "V2_REDIS_LUA: ok=%d booked=%d dbAttempts=%d (drop=%.1f%%) avg=%.2fms P95=%.2fms P99=%.2fms QPS=%.1f%n",
                capacity, totalUsers,
                v1.successCount, v1.finalBookedCount, v1.dbBookAttempts, v1.stats.avgMs, v1.stats.p95Ms, v1.stats.p99Ms, v1.stats.qps,
                v2.successCount, v2.finalBookedCount, v2.dbBookAttempts, dbWriteDropPct, v2.stats.avgMs, v2.stats.p95Ms, v2.stats.p99Ms, v2.stats.qps);

        // 严格防超卖 & 零重复预约校验
        assertEquals(capacity, v1.successCount, "V1 成功预约数必须严格等于 20");
        assertEquals(capacity, v1.finalBookedCount, "V1 DB booked_count 必须严格等于 20");
        assertEquals(capacity, v1.distinctBookedEntitlements, "V1 必须无同一权益重复预约");

        assertEquals(capacity, v2.successCount, "V2 成功预约数必须严格等于 20");
        assertEquals(capacity, v2.finalBookedCount, "V2 DB booked_count 必须严格等于 20");
        assertEquals(capacity, v2.distinctBookedEntitlements, "V2 必须无同一权益重复预约");

        // V2 Redis Lua 拦截了 280 次无效抢约流量不打 MySQL 行锁
        assertEquals(totalUsers, v1.dbBookAttempts, "V1 所有 300 次请求均进入 MySQL 行锁竞争");
        assertEquals(capacity, v2.dbBookAttempts, "V2 仅放行 20 次有效名额进入 MySQL 写库");
        assertTrue(v2.stats.p99Ms < v1.stats.p99Ms, "V2 P99 延迟应显著低于 V1 行锁排队");

        // 附加：同一张权益 50 线程并发抢同一时段 -> 仅成功 1 次
        verifySingleEntitlementZeroDoubleBooking();
    }

    private void verifySingleEntitlementZeroDoubleBooking() throws Exception {
        final int concurrentThreads = 50;
        AtomicInteger dbBooked = new AtomicInteger(0);
        AtomicInteger redisRemain = new AtomicInteger(20);
        ConcurrentHashMap<String, String> holdMap = new ConcurrentHashMap<>();
        AtomicBoolean entStillUnused = new AtomicBoolean(true);
        AtomicInteger insertedReservations = new AtomicInteger(0);

        ReservationServiceImpl service = buildBookingService(
                20, dbBooked, new AtomicInteger(), redisRemain, holdMap,
                Map.of(999L, entStillUnused), insertedReservations, 0L);

        AtomicInteger successes = new AtomicInteger();
        runConcurrentBenchmark(concurrentThreads, concurrentThreads, i -> {
            ReservationCreateReqVO req = new ReservationCreateReqVO();
            req.setEntitlementId(999L);
            req.setStoreId(1L);
            req.setSlotId(500L);
            req.setMode(ReservationServiceImpl.MODE_V2_REDIS_LUA);
            try {
                service.createReservation(1000L, req);
                successes.incrementAndGet();
            } catch (BusinessException ignored) {
                // expected duplicate hold / CAS rejection
            }
        });

        assertEquals(1, successes.get(), "同一张权益 50 并发抢约仅允许成功 1 次");
        assertEquals(1, insertedReservations.get(), "仅允许生成 1 条预约单");
        assertEquals(1, dbBooked.get(), "仅允许扣减 1 个时段名额（失败事务自动回滚）");
        assertEquals(19, redisRemain.get(), "DB 事务回滚后 Redis 预扣名额必须精确回补至 19");
    }

    // ==================== 实验 C：高并发冲突与防资损压测 ====================

    @Test
    void experimentC1_hundredThreadsDuplicateVerifyOnlyOneFlow() throws Exception {
        final int threads = 100;
        ConcurrentHashMap<String, ReentrantLock> lockTable = new ConcurrentHashMap<>();
        ConflictWorld world = new ConflictWorld(lockTable, true);

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger rejectedCount = new AtomicInteger();

        BenchmarkStats stats = runConcurrentBenchmark(threads, threads, i -> {
            VerifyCodeReqVO req = new VerifyCodeReqVO();
            req.setVerifyCode("SFCONFLICT01");
            req.setStoreId(1L);
            try {
                world.clerkService.verifyByCode(200L + i, 1L, req);
                successCount.incrementAndGet();
            } catch (BusinessException expected) {
                rejectedCount.incrementAndGet();
            }
        });

        System.out.printf(
                "[BENCHMARK-C1] 100-Thread Duplicate Verify | success=%d rejected=%d flows=%d rsvStatus=%s entStatus=%s P99=%.2fms%n",
                successCount.get(), rejectedCount.get(), world.verifyFlows.size(),
                world.reservation.getStatus(), world.entitlement.getStatus(), stats.p99Ms);

        assertEquals(1, successCount.get(), "100 线程重复核销同一核销码必须仅成功 1 次");
        assertEquals(threads - 1, rejectedCount.get());
        assertEquals(1, world.verifyFlows.size(), "必须仅生成 1 条核销流水");
        assertEquals(ReservationStatusEnum.VERIFIED.getCode(), world.reservation.getStatus());
        assertEquals(EntitlementStatusEnum.VERIFIED.getCode(), world.entitlement.getStatus());
    }

    @Test
    void experimentC2_concurrentCancelVsVerifyAlwaysConsistent() throws Exception {
        final int rounds = 20;
        int verifyWins = 0;
        int cancelWins = 0;

        for (int r = 0; r < rounds; r++) {
            ConcurrentHashMap<String, ReentrantLock> lockTable = new ConcurrentHashMap<>();
            ConflictWorld world = new ConflictWorld(lockTable, false);

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            AtomicBoolean verifyOk = new AtomicBoolean(false);
            AtomicBoolean cancelOk = new AtomicBoolean(false);

            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<?> f1 = pool.submit(() -> {
                ready.countDown();
                awaitQuietly(go);
                try {
                    VerifyCodeReqVO req = new VerifyCodeReqVO();
                    req.setVerifyCode("SFCONFLICT01");
                    req.setStoreId(1L);
                    world.clerkService.verifyByCode(201L, 1L, req);
                    verifyOk.set(true);
                } catch (BusinessException ignored) {
                }
            });
            Future<?> f2 = pool.submit(() -> {
                ready.countDown();
                awaitQuietly(go);
                try {
                    world.lifecycleService.cancelReservationByUser(100L, world.reservation.getId(), "行程变更");
                    if (ReservationStatusEnum.CANCELED.getCode().equals(world.reservation.getStatus())) {
                        cancelOk.set(true);
                    }
                } catch (BusinessException ignored) {
                }
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
            pool.shutdown();

            // 严格互斥：有且仅有一方成功，状态、名额与流水 100% 一致
            assertTrue(verifyOk.get() ^ cancelOk.get(),
                    "第 " + r + " 轮并发取消 vs 核销必须严格二选一成功, verifyOk=" + verifyOk.get() + ", cancelOk=" + cancelOk.get());
            if (verifyOk.get()) {
                verifyWins++;
                assertEquals(ReservationStatusEnum.VERIFIED.getCode(), world.reservation.getStatus());
                assertEquals(EntitlementStatusEnum.VERIFIED.getCode(), world.entitlement.getStatus());
                assertEquals(1, world.verifyFlows.size());
                assertEquals(1, world.slotBookedCount.get());
            } else {
                cancelWins++;
                assertEquals(ReservationStatusEnum.CANCELED.getCode(), world.reservation.getStatus());
                assertEquals(EntitlementStatusEnum.UNUSED.getCode(), world.entitlement.getStatus());
                assertEquals(0, world.verifyFlows.size());
                assertEquals(0, world.slotBookedCount.get());
            }
        }

        System.out.printf(
                "[BENCHMARK-C2] Concurrent Cancel vs Verify (%d rounds) | verifyWins=%d cancelWins=%d inconsistencies=0%n",
                rounds, verifyWins, cancelWins);
    }

    @Test
    void experimentC3_concurrentRefundVsVerifyZeroFundLoss() throws Exception {
        final int rounds = 20;
        int verifyWins = 0;
        int refundWins = 0;

        for (int r = 0; r < rounds; r++) {
            ConcurrentHashMap<String, ReentrantLock> lockTable = new ConcurrentHashMap<>();
            ConflictWorld world = new ConflictWorld(lockTable, false);

            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            AtomicBoolean verifyOk = new AtomicBoolean(false);
            AtomicBoolean refundOk = new AtomicBoolean(false);

            ExecutorService pool = Executors.newFixedThreadPool(2);
            Future<?> f1 = pool.submit(() -> {
                ready.countDown();
                awaitQuietly(go);
                try {
                    VerifyCodeReqVO req = new VerifyCodeReqVO();
                    req.setVerifyCode("SFCONFLICT01");
                    req.setStoreId(1L);
                    world.clerkService.verifyByCode(201L, 1L, req);
                    verifyOk.set(true);
                } catch (BusinessException ignored) {
                }
            });
            Future<?> f2 = pool.submit(() -> {
                ready.countDown();
                awaitQuietly(go);
                try {
                    world.refundGuardService.lockAndPrepareRefundForOrder(world.entitlement.getOrderId());
                    refundOk.set(true);
                } catch (BusinessException ignored) {
                }
            });

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            f1.get(5, TimeUnit.SECONDS);
            f2.get(5, TimeUnit.SECONDS);
            pool.shutdown();

            // 严格防资损：绝不允许“既退了款又核销了券”
            assertTrue(verifyOk.get() ^ refundOk.get(),
                    "第 " + r + " 轮并发退款 vs 核销必须严格二选一成功，杜绝资损");
            if (verifyOk.get()) {
                verifyWins++;
                assertEquals(EntitlementStatusEnum.VERIFIED.getCode(), world.entitlement.getStatus());
                assertEquals(ReservationStatusEnum.VERIFIED.getCode(), world.reservation.getStatus());
                assertEquals(1, world.verifyFlows.size());
                assertEquals(1, world.slotBookedCount.get());
            } else {
                refundWins++;
                assertEquals(EntitlementStatusEnum.REFUNDING.getCode(), world.entitlement.getStatus());
                assertEquals(ReservationStatusEnum.CANCELED.getCode(), world.reservation.getStatus());
                assertEquals(0, world.verifyFlows.size());
                assertEquals(0, world.slotBookedCount.get());
            }
        }

        System.out.printf(
                "[BENCHMARK-C3] Concurrent Refund vs Verify (%d rounds) | verifyWins=%d refundWins=%d fundLoss=0%n",
                rounds, verifyWins, refundWins);
    }

    @Test
    void experimentC4_fiftyThreadsDuplicateCancelReleasesSlotExactlyOnce() throws Exception {
        final int threads = 50;
        ConcurrentHashMap<String, ReentrantLock> lockTable = new ConcurrentHashMap<>();
        ConflictWorld world = new ConflictWorld(lockTable, false);

        runConcurrentBenchmark(threads, threads, i -> {
            try {
                world.lifecycleService.cancelReservationByUser(100L, world.reservation.getId(), "重复点击取消");
            } catch (BusinessException ignored) {
                // concurrent lock contention is acceptable
            }
        });

        System.out.printf(
                "[BENCHMARK-C4] 50-Thread Duplicate Cancel | releaseCalls=%d finalBooked=%d outboxPromoteMsgs=%d%n",
                world.releaseSlotCalls.get(), world.slotBookedCount.get(), world.waitlistPromoteMessages.get());

        assertEquals(1, world.releaseSlotCalls.get(), "重复取消仅允许释放 1 次门店名额");
        assertEquals(0, world.slotBookedCount.get(), "名额不可减为负数");
        assertEquals(1, world.waitlistPromoteMessages.get(), "仅允许写入 1 条候补顺延转正消息");
        assertEquals(ReservationStatusEnum.CANCELED.getCode(), world.reservation.getStatus());
        assertEquals(EntitlementStatusEnum.UNUSED.getCode(), world.entitlement.getStatus());
    }

    // ==================== 辅助构建器与并发压测引擎 ====================

    private BookingRunResult runBookingContentionExperiment(String mode, int capacity, int totalUsers,
                                                            int threads, long simulatedRowLockNanos) throws Exception {
        AtomicInteger dbBooked = new AtomicInteger(0);
        AtomicInteger dbBookAttempts = new AtomicInteger(0);
        AtomicInteger redisRemain = new AtomicInteger(capacity);
        ConcurrentHashMap<String, String> holdMap = new ConcurrentHashMap<>();
        Map<Long, AtomicBoolean> entitlementUnusedFlags = new ConcurrentHashMap<>();
        for (int i = 1; i <= totalUsers; i++) {
            entitlementUnusedFlags.put((long) i, new AtomicBoolean(true));
        }
        AtomicInteger insertedReservations = new AtomicInteger(0);
        Set<Long> bookedEntIds = ConcurrentHashMap.newKeySet();

        ReservationServiceImpl service = buildBookingService(
                capacity, dbBooked, dbBookAttempts, redisRemain, holdMap,
                entitlementUnusedFlags, insertedReservations, simulatedRowLockNanos);

        AtomicInteger successCount = new AtomicInteger(0);
        BenchmarkStats stats = runConcurrentBenchmark(threads, totalUsers, idx -> {
            long id = idx + 1L;
            ReservationCreateReqVO req = new ReservationCreateReqVO();
            req.setEntitlementId(id);
            req.setStoreId(1L);
            req.setSlotId(500L);
            req.setMode(mode);
            try {
                ReservationResVO vo = service.createReservation(id, req);
                if (vo != null) {
                    successCount.incrementAndGet();
                    bookedEntIds.add(vo.getEntitlementId());
                }
            } catch (BusinessException ignored) {
                // expected slot-full rejection
            }
        });

        return new BookingRunResult(successCount.get(), dbBooked.get(), dbBookAttempts.get(),
                bookedEntIds.size(), stats);
    }

    private ReservationServiceImpl buildBookingService(int capacity,
                                                       AtomicInteger dbBooked,
                                                       AtomicInteger dbBookAttempts,
                                                       AtomicInteger redisRemain,
                                                       ConcurrentHashMap<String, String> holdMap,
                                                       Map<Long, AtomicBoolean> entUnusedFlags,
                                                       AtomicInteger insertedReservations,
                                                       long simulatedRowLockNanos) {
        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城旗舰店");
        store.setStatus(1);
        store.setDelFlag(false);

        ShopStoreSlot slot = buildSlot(500L, 1L, LocalDate.now().plusDays(1),
                LocalTime.of(19, 0), LocalTime.of(20, 30), capacity, 0);

        ShopPackageEntitlementMapper entitlementMapper = mock(ShopPackageEntitlementMapper.class);
        when(entitlementMapper.selectById(anyLong())).thenAnswer(inv -> {
            long entId = inv.getArgument(0);
            AtomicBoolean unused = entUnusedFlags.get(entId);
            if (unused == null) {
                return null;
            }
            ShopPackageEntitlement ent = new ShopPackageEntitlement();
            ent.setId(entId);
            ent.setUserId(entId == 999L ? 1000L : entId);
            ent.setGoodsName("双人招牌套餐");
            ent.setStatus(unused.get() ? EntitlementStatusEnum.UNUSED.getCode() : EntitlementStatusEnum.RESERVED.getCode());
            ent.setExpireTime(new Date(System.currentTimeMillis() + 86400_000L * 10));
            return ent;
        });
        when(entitlementMapper.update(any(), any())).thenAnswer(inv -> {
            // 通过提取 wrapper 中的参数值来定位权益 ID（或简化为检查所有未使用权益）
            Object wrapper = inv.getArgument(1);
            Long entId = extractLongParamFromWrapper(wrapper, entUnusedFlags.keySet());
            if (entId == null) {
                return 0;
            }
            return entUnusedFlags.get(entId).compareAndSet(true, false) ? 1 : 0;
        });

        ShopStoreMapper storeMapper = mock(ShopStoreMapper.class);
        when(storeMapper.selectOne(any())).thenReturn(store);

        Object dbRowLock = new Object();
        ShopStoreSlotMapper slotMapper = mock(ShopStoreSlotMapper.class);
        when(slotMapper.selectById(500L)).thenAnswer(inv -> {
            ShopStoreSlot copy = buildSlot(500L, 1L, slot.getSlotDate(), slot.getStartTime(), slot.getEndTime(),
                    capacity, dbBooked.get());
            return copy;
        });
        // 模拟真实 MySQL 事务回滚：使用 Spring AbstractPlatformTransactionManager，若事务内权益 CAS 失败抛异常，自动回滚 tryBookSlot 增量
        ThreadLocal<Boolean> txBookedFlag = ThreadLocal.withInitial(() -> false);
        org.springframework.transaction.PlatformTransactionManager rollbackAwareTxManager =
                new org.springframework.transaction.support.AbstractPlatformTransactionManager() {
                    @Override
                    protected Object doGetTransaction() {
                        return new Object();
                    }

                    @Override
                    protected void doBegin(Object transaction, org.springframework.transaction.TransactionDefinition definition) {
                        txBookedFlag.set(false);
                    }

                    @Override
                    protected void doCommit(org.springframework.transaction.support.DefaultTransactionStatus status) {
                        txBookedFlag.remove();
                    }

                    @Override
                    protected void doRollback(org.springframework.transaction.support.DefaultTransactionStatus status) {
                        if (Boolean.TRUE.equals(txBookedFlag.get())) {
                            synchronized (dbRowLock) {
                                dbBooked.decrementAndGet();
                            }
                        }
                        txBookedFlag.remove();
                    }
                };

        when(slotMapper.tryBookSlot(500L)).thenAnswer(inv -> {
            dbBookAttempts.incrementAndGet();
            synchronized (dbRowLock) {
                if (simulatedRowLockNanos > 0) {
                    LockSupport.parkNanos(simulatedRowLockNanos);
                }
                if (dbBooked.get() < capacity) {
                    dbBooked.incrementAndGet();
                    txBookedFlag.set(true);
                    return 1;
                }
                return 0;
            }
        });

        AtomicLong rsvIdSeq = new AtomicLong(1000L);
        ShopReservationMapper reservationMapper = mock(ShopReservationMapper.class);
        when(reservationMapper.insert(any(ShopReservation.class))).thenAnswer(inv -> {
            ShopReservation r = inv.getArgument(0);
            r.setId(rsvIdSeq.incrementAndGet());
            insertedReservations.incrementAndGet();
            return 1;
        });

        SlotReservationRateLimiter rateLimiter = mock(SlotReservationRateLimiter.class);
        when(rateLimiter.allowReserve(anyLong(), anyLong())).thenReturn(true);

        Object luaMonitor = new Object();
        RedisCache redisCache = mock(RedisCache.class);
        when(redisCache.luaReserveSlot(anyString(), anyString(), anyString(), anyInt())).thenAnswer(inv -> {
            String holdKey = inv.getArgument(1);
            String requestId = inv.getArgument(2);
            synchronized (luaMonitor) {
                if (holdMap.containsKey(holdKey)) {
                    return -3L;
                }
                if (redisRemain.get() <= 0) {
                    return -1L;
                }
                redisRemain.decrementAndGet();
                holdMap.put(holdKey, requestId);
                return 1L;
            }
        });
        when(redisCache.luaReleaseSlot(anyString(), anyString(), anyString())).thenAnswer(inv -> {
            String holdKey = inv.getArgument(1);
            String requestId = inv.getArgument(2);
            synchronized (luaMonitor) {
                if (requestId.equals(holdMap.get(holdKey))) {
                    holdMap.remove(holdKey);
                    redisRemain.incrementAndGet();
                    return 1L;
                }
                return 0L;
            }
        });
        when(redisCache.deleteObject(anyString())).thenAnswer(inv -> {
            holdMap.remove(inv.getArgument(0));
            return true;
        });

        StoreCacheSyncSupport cacheSyncSupport = mock(StoreCacheSyncSupport.class);
        IFulfillmentOutboxPublisher outboxPublisher = mock(IFulfillmentOutboxPublisher.class);

        // 使用反射构造包私有构造函数以便直接传入模拟依赖
        return new ReservationServiceImpl(
                entitlementMapper, storeMapper, slotMapper, reservationMapper,
                new EntitlementStateMachine(), rateLimiter, redisCache, cacheSyncSupport,
                new org.springframework.beans.factory.ObjectProvider<>() {
                    @Override
                    public IFulfillmentOutboxPublisher getObject(Object... args) {
                        return outboxPublisher;
                    }

                    @Override
                    public IFulfillmentOutboxPublisher getIfAvailable() {
                        return outboxPublisher;
                    }

                    @Override
                    public IFulfillmentOutboxPublisher getIfUnique() {
                        return outboxPublisher;
                    }

                    @Override
                    public IFulfillmentOutboxPublisher getObject() {
                        return outboxPublisher;
                    }
                },
                rollbackAwareTxManager);
    }

    /**
     * 用于实验 C（核销/取消/退款高并发冲突）的线程安全内存世界，完整模拟数据库 CAS 行锁与唯一键约束。
     */
    private static class ConflictWorld {
        final ShopPackageEntitlement entitlement;
        final ShopReservation reservation;
        final AtomicInteger slotBookedCount = new AtomicInteger(1);
        final AtomicInteger releaseSlotCalls = new AtomicInteger(0);
        final AtomicInteger waitlistPromoteMessages = new AtomicInteger(0);
        final Map<String, ShopVerificationFlow> verifyFlows = new ConcurrentHashMap<>();
        final ClerkVerificationServiceImpl clerkService;
        final ReservationLifecycleServiceImpl lifecycleService;
        final PackageRefundGuardServiceImpl refundGuardService;

        ConflictWorld(ConcurrentHashMap<String, ReentrantLock> lockTable, boolean allowCancelAfterWindow) {
            java.time.LocalDateTime startDt = java.time.LocalDateTime.now().plusMinutes(10).withSecond(0).withNano(0);
            LocalDate slotDate = startDt.toLocalDate();
            LocalTime startTime = startDt.toLocalTime();
            LocalTime endTime = startTime.isAfter(LocalTime.of(23, 30))
                    ? LocalTime.of(23, 59)
                    : startTime.plusMinutes(25);

            this.entitlement = new ShopPackageEntitlement();
            this.entitlement.setId(700L);
            this.entitlement.setOrderId(800L);
            this.entitlement.setUserId(100L);
            this.entitlement.setGoodsName("双人招牌套餐");
            this.entitlement.setCancelDeadlineMinutes(0);
            this.entitlement.setNoShowGraceMinutes(30);
            this.entitlement.setStatus(EntitlementStatusEnum.RESERVED.getCode());

            this.reservation = new ShopReservation();
            this.reservation.setId(900L);
            this.reservation.setReservationNo("RSV900");
            this.reservation.setEntitlementId(700L);
            this.reservation.setUserId(100L);
            this.reservation.setStoreId(1L);
            this.reservation.setSlotId(500L);
            this.reservation.setSlotDate(slotDate);
            this.reservation.setSlotStartTime(startTime);
            this.reservation.setSlotEndTime(endTime);
            this.reservation.setVerifyCode("SFCONFLICT01");
            this.reservation.setStatus(ReservationStatusEnum.RESERVED.getCode());

            Object dbMonitor = new Object();

            ShopReservationMapper rsvMapper = mock(ShopReservationMapper.class);
            when(rsvMapper.selectOne(any())).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    return copyReservation(reservation);
                }
            });
            when(rsvMapper.selectById(900L)).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    return copyReservation(reservation);
                }
            });
            when(rsvMapper.update(any(), any())).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    String sqlSet = extractParamValuesText(inv.getArgument(1));
                    if (!ReservationStatusEnum.RESERVED.getCode().equals(reservation.getStatus())) {
                        return 0;
                    }
                    if (sqlSet.contains(ReservationStatusEnum.VERIFIED.getCode())) {
                        reservation.setStatus(ReservationStatusEnum.VERIFIED.getCode());
                        return 1;
                    }
                    if (sqlSet.contains(ReservationStatusEnum.CANCELED.getCode())) {
                        reservation.setStatus(ReservationStatusEnum.CANCELED.getCode());
                        return 1;
                    }
                    return 0;
                }
            });

            ShopPackageEntitlementMapper entMapper = mock(ShopPackageEntitlementMapper.class);
            when(entMapper.selectById(700L)).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    return copyEntitlement(entitlement);
                }
            });
            when(entMapper.selectList(any())).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    return List.of(copyEntitlement(entitlement));
                }
            });
            when(entMapper.selectCount(any())).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    return EntitlementStatusEnum.VERIFIED.getCode().equals(entitlement.getStatus()) ? 0L : 1L;
                }
            });
            when(entMapper.update(any(), any())).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    String params = extractParamValuesText(inv.getArgument(1));
                    if (!EntitlementStatusEnum.RESERVED.getCode().equals(entitlement.getStatus())) {
                        return 0;
                    }
                    if (params.contains(EntitlementStatusEnum.VERIFIED.getCode())) {
                        entitlement.setStatus(EntitlementStatusEnum.VERIFIED.getCode());
                        return 1;
                    }
                    if (params.contains(EntitlementStatusEnum.UNUSED.getCode())) {
                        entitlement.setStatus(EntitlementStatusEnum.UNUSED.getCode());
                        return 1;
                    }
                    if (params.contains(EntitlementStatusEnum.REFUNDING.getCode())) {
                        entitlement.setStatus(EntitlementStatusEnum.REFUNDING.getCode());
                        return 1;
                    }
                    return 0;
                }
            });

            ShopVerificationFlowMapper flowMapper = mock(ShopVerificationFlowMapper.class);
            when(flowMapper.insert(any(ShopVerificationFlow.class))).thenAnswer(inv -> {
                ShopVerificationFlow flow = inv.getArgument(0);
                synchronized (dbMonitor) {
                    if (verifyFlows.containsKey(flow.getVerifyFlowKey())) {
                        throw new DuplicateKeyException("duplicate verify_flow_key");
                    }
                    flow.setId(1L);
                    verifyFlows.put(flow.getVerifyFlowKey(), flow);
                    return 1;
                }
            });

            ShopStore store = new ShopStore();
            store.setId(1L);
            store.setName("万象城旗舰店");
            ShopStoreMapper storeMapper = mock(ShopStoreMapper.class);
            when(storeMapper.selectById(1L)).thenReturn(store);

            ShopStoreSlotMapper slotMapper = mock(ShopStoreSlotMapper.class);
            when(slotMapper.selectById(500L)).thenAnswer(inv ->
                    buildSlot(500L, 1L, slotDate, reservation.getSlotStartTime(), reservation.getSlotEndTime(),
                            20, slotBookedCount.get()));
            when(slotMapper.tryReleaseSlot(500L)).thenAnswer(inv -> {
                synchronized (dbMonitor) {
                    if (slotBookedCount.get() > 0) {
                        slotBookedCount.decrementAndGet();
                        releaseSlotCalls.incrementAndGet();
                        return 1;
                    }
                    return 0;
                }
            });

            OrderMapper orderMapper = mock(OrderMapper.class);
            when(orderMapper.update(any(), any())).thenReturn(1);

            RedisLock redisLock = createInMemoryRedisLock(lockTable);
            RedisCache redisCache = mock(RedisCache.class);
            StoreCacheSyncSupport cacheSyncSupport = mock(StoreCacheSyncSupport.class);

            IFulfillmentOutboxPublisher outboxPublisher = (msgKey, topic, bizId, exchange, routingKey, payload, delayMs) -> {
                if (msgKey != null && msgKey.startsWith("WAITLIST_PROMOTE:")) {
                    waitlistPromoteMessages.incrementAndGet();
                }
            };

            ReservationStateMachine rsvSm = new ReservationStateMachine();
            EntitlementStateMachine entSm = new EntitlementStateMachine();

            this.clerkService = new ClerkVerificationServiceImpl(
                    rsvMapper, entMapper, flowMapper, storeMapper, slotMapper, orderMapper,
                    rsvSm, entSm, redisLock, redisCache, (org.springframework.transaction.PlatformTransactionManager) null);

            this.lifecycleService = new ReservationLifecycleServiceImpl(
                    rsvMapper, entMapper, slotMapper, rsvSm, entSm, redisLock, cacheSyncSupport,
                    new org.springframework.beans.factory.ObjectProvider<>() {
                        @Override
                        public IFulfillmentOutboxPublisher getObject(Object... args) {
                            return outboxPublisher;
                        }

                        @Override
                        public IFulfillmentOutboxPublisher getIfAvailable() {
                            return outboxPublisher;
                        }

                        @Override
                        public IFulfillmentOutboxPublisher getIfUnique() {
                            return outboxPublisher;
                        }

                        @Override
                        public IFulfillmentOutboxPublisher getObject() {
                            return outboxPublisher;
                        }
                    },
                    null);

            this.refundGuardService = new PackageRefundGuardServiceImpl(
                    entMapper, rsvMapper, lifecycleService, mock(IWaitlistService.class),
                    mock(IGoodsService.class), entSm, redisLock,
                    (org.springframework.transaction.PlatformTransactionManager) null);
        }

        private static ShopReservation copyReservation(ShopReservation src) {
            ShopReservation copy = new ShopReservation();
            copy.setId(src.getId());
            copy.setReservationNo(src.getReservationNo());
            copy.setEntitlementId(src.getEntitlementId());
            copy.setUserId(src.getUserId());
            copy.setStoreId(src.getStoreId());
            copy.setSlotId(src.getSlotId());
            copy.setSlotDate(src.getSlotDate());
            copy.setSlotStartTime(src.getSlotStartTime());
            copy.setSlotEndTime(src.getSlotEndTime());
            copy.setVerifyCode(src.getVerifyCode());
            copy.setStatus(src.getStatus());
            return copy;
        }

        private static ShopPackageEntitlement copyEntitlement(ShopPackageEntitlement src) {
            ShopPackageEntitlement copy = new ShopPackageEntitlement();
            copy.setId(src.getId());
            copy.setOrderId(src.getOrderId());
            copy.setUserId(src.getUserId());
            copy.setGoodsName(src.getGoodsName());
            copy.setCancelDeadlineMinutes(src.getCancelDeadlineMinutes());
            copy.setNoShowGraceMinutes(src.getNoShowGraceMinutes());
            copy.setStatus(src.getStatus());
            return copy;
        }
    }

    private static RedisLock createInMemoryRedisLock(ConcurrentHashMap<String, ReentrantLock> lockTable) {
        RedisLock redisLock = mock(RedisLock.class);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), any(TimeUnit.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            long wait = inv.getArgument(1);
            TimeUnit unit = inv.getArgument(3);
            ReentrantLock lock = lockTable.computeIfAbsent(key, k -> new ReentrantLock());
            return lock.tryLock(wait, unit);
        });
        when(redisLock.lock(anyString(), anyInt())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            ReentrantLock lock = lockTable.computeIfAbsent(key, k -> new ReentrantLock());
            return lock.tryLock();
        });
        org.mockito.Mockito.doAnswer(inv -> {
            String key = inv.getArgument(0);
            ReentrantLock lock = lockTable.get(key);
            if (lock != null && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
            return null;
        }).when(redisLock).unLock(anyString());
        return redisLock;
    }

    private static ShopStoreSlot buildSlot(Long id, Long storeId, LocalDate date,
                                           LocalTime start, LocalTime end, int totalCap, int booked) {
        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setId(id);
        slot.setStoreId(storeId);
        slot.setSlotDate(date);
        slot.setSlotCode("S-" + id);
        slot.setSlotName("晚市档 " + start);
        slot.setStartTime(start);
        slot.setEndTime(end);
        slot.setTotalCapacity(totalCap);
        slot.setBookedCount(booked);
        slot.setStatus(1);
        return slot;
    }

    @SuppressWarnings("unchecked")
    private static Long extractLongParamFromWrapper(Object wrapper, Set<Long> knownIds) {
        if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw) {
            aw.getSqlSegment();
            Map<String, Object> params = aw.getParamNameValuePairs();
            for (Object val : params.values()) {
                if (val instanceof Long l && knownIds.contains(l)) {
                    return l;
                }
            }
        }
        return null;
    }

    private static String extractParamValuesText(Object wrapper) {
        if (wrapper instanceof com.baomidou.mybatisplus.core.conditions.AbstractWrapper<?, ?, ?> aw) {
            aw.getSqlSegment();
            return String.valueOf(aw.getParamNameValuePairs().values());
        }
        return "";
    }

    private static BenchmarkStats runConcurrentBenchmark(int threads, int totalTasks,
                                                         java.util.function.IntConsumer task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(totalTasks);
        List<Long> latenciesNanos = Collections.synchronizedList(new ArrayList<>(totalTasks));

        for (int i = 0; i < totalTasks; i++) {
            final int idx = i;
            pool.submit(() -> {
                awaitQuietly(startGate);
                long t0 = System.nanoTime();
                try {
                    task.accept(idx);
                } finally {
                    latenciesNanos.add(System.nanoTime() - t0);
                    doneGate.countDown();
                }
            });
        }

        long wallStart = System.nanoTime();
        startGate.countDown();
        assertTrue(doneGate.await(30, TimeUnit.SECONDS), "并发压测任务超时");
        long wallNanos = Math.max(1L, System.nanoTime() - wallStart);
        pool.shutdown();

        long[] sorted = latenciesNanos.stream().mapToLong(Long::longValue).sorted().toArray();
        double avgMs = Arrays.stream(sorted).average().orElse(0.0) / 1_000_000.0;
        double p95Ms = sorted[Math.min(sorted.length - 1, (int) Math.ceil(sorted.length * 0.95) - 1)] / 1_000_000.0;
        double p99Ms = sorted[Math.min(sorted.length - 1, (int) Math.ceil(sorted.length * 0.99) - 1)] / 1_000_000.0;
        double qps = totalTasks / (wallNanos / 1_000_000_000.0);
        return new BenchmarkStats(qps, avgMs, p95Ms, p99Ms);
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record BenchmarkStats(double qps, double avgMs, double p95Ms, double p99Ms) {
    }

    private record BookingRunResult(int successCount, int finalBookedCount, int dbBookAttempts,
                                    int distinctBookedEntitlements, BenchmarkStats stats) {
    }
}
