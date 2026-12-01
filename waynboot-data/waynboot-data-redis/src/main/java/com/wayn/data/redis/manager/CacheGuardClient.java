package com.wayn.data.redis.manager;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 通用缓存治理组件（防穿透 / 防击穿 / 防雪崩）。
 *
 * <ul>
 *   <li><b>防缓存穿透</b>：支持 Redisson {@code RBloomFilter} 前置拦截非法 ID + 查询为空时写入短 TTL 空值哨兵；</li>
 *   <li><b>防缓存击穿</b>：同时提供「互斥锁重建（强一致优先）」与「逻辑过期 + 异步线程池重建（高可用优先）」双策略；</li>
 *   <li><b>防缓存雪崩</b>：所有缓存写入统一叠加 0%~15% 随机 TTL 抖动，错峰过期。</li>
 * </ul>
 */
@Slf4j
@Component
public class CacheGuardClient {

    /**
     * 空对象哨兵标记，用于区分“缓存未命中”与“数据库明确不存在”
     */
    static final String NULL_SENTINEL = "__SLOTFLOW_NULL__";

    /**
     * 空值缓存默认 TTL（秒）
     */
    private static final int DEFAULT_NULL_TTL_SECONDS = 60;

    /**
     * 互斥锁重建默认重试次数（迭代重试，避免递归引发栈溢出）
     */
    private static final int MAX_MUTEX_RETRIES = 3;

    /**
     * 互斥锁等待耗时（毫秒）
     */
    private static final long MUTEX_WAIT_MILLIS = 100L;

    /**
     * 互斥锁租约时间（毫秒）
     */
    private static final long MUTEX_LEASE_MILLIS = 10_000L;

    /**
     * 逻辑过期异步重建锁租约时间（秒）
     */
    private static final int ASYNC_REBUILD_LEASE_SECONDS = 10;

    private final RedisCache redisCache;
    private final RedisLock redisLock;
    private final RedissonClient redissonClient;
    private final ExecutorService rebuildExecutor;

    @Autowired
    public CacheGuardClient(RedisCache redisCache, RedisLock redisLock, RedissonClient redissonClient) {
        this(redisCache, redisLock, redissonClient, new ThreadPoolExecutor(
                2,
                8,
                60L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(256),
                runnable -> {
                    Thread thread = new Thread(runnable, "slotflow-cache-rebuild");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.DiscardPolicy()));
    }

    CacheGuardClient(RedisCache redisCache, RedisLock redisLock, RedissonClient redissonClient,
                     ExecutorService rebuildExecutor) {
        this.redisCache = redisCache;
        this.redisLock = redisLock;
        this.redissonClient = redissonClient;
        this.rebuildExecutor = rebuildExecutor;
    }

    /**
     * 初始化布隆过滤器。
     *
     * @param bloomName          布隆过滤器名称
     * @param expectedInsertions 预计元素数量
     * @param falseProbability   误判率（如 0.01）
     */
    public void initBloomFilter(String bloomName, long expectedInsertions, double falseProbability) {
        if (redissonClient == null || StringUtils.isBlank(bloomName)) {
            return;
        }
        RBloomFilter<String> bloomFilter = redissonClient.getBloomFilter(bloomName);
        bloomFilter.tryInit(expectedInsertions, falseProbability);
    }

    /**
     * 向布隆过滤器添加合法业务 ID。
     *
     * @param bloomName 布隆过滤器名称
     * @param id        业务 ID
     */
    public void addToBloomFilter(String bloomName, Object id) {
        if (redissonClient == null || StringUtils.isBlank(bloomName) || id == null) {
            return;
        }
        RBloomFilter<String> bloomFilter = redissonClient.getBloomFilter(bloomName);
        if (bloomFilter.isExists()) {
            bloomFilter.add(String.valueOf(id));
        }
    }

    /**
     * 校验 ID 是否可能存在于布隆过滤器。
     * 若布隆过滤器尚未初始化，则平滑放行以免误拦正常请求。
     */
    public boolean mightContain(String bloomName, Object id) {
        if (redissonClient == null || StringUtils.isBlank(bloomName) || id == null) {
            return true;
        }
        RBloomFilter<String> bloomFilter = redissonClient.getBloomFilter(bloomName);
        if (!bloomFilter.isExists()) {
            return true;
        }
        return bloomFilter.contains(String.valueOf(id));
    }

    /**
     * 互斥锁防击穿 + 空值/布隆防穿透 + 随机 TTL 防雪崩查询。
     * 适合对数据一致性要求高于极端吞吐的详情或配置查询场景。
     *
     * @param cacheKey       缓存 Key
     * @param lockKey        互斥锁 Key
     * @param bloomName      可选布隆过滤器名称（为空时跳过布隆校验）
     * @param id             业务 ID
     * @param dbFallback     数据库回源函数
     * @param baseTtlSeconds 基础过期时间（秒）
     * @param <R>            返回值类型
     * @param <ID>           业务 ID 类型
     * @return 查询结果，不存在时返回 null
     */
    @SuppressWarnings("unchecked")
    public <R, ID> R queryWithMutex(String cacheKey, String lockKey, String bloomName,
                                    ID id, Function<ID, R> dbFallback, int baseTtlSeconds) {
        if (StringUtils.isNotBlank(bloomName) && !mightContain(bloomName, id)) {
            return null;
        }

        Object cached = redisCache.getCacheObject(cacheKey);
        if (cached != null) {
            return isNullSentinel(cached) ? null : (R) cached;
        }

        for (int attempt = 0; attempt < MAX_MUTEX_RETRIES; attempt++) {
            boolean locked = redisLock.tryLock(lockKey, MUTEX_WAIT_MILLIS, MUTEX_LEASE_MILLIS, TimeUnit.MILLISECONDS);
            if (!locked) {
                // 等待获取锁超时后先重查一次缓存，若已被其他线程重建则直接返回
                Object retryCached = redisCache.getCacheObject(cacheKey);
                if (retryCached != null) {
                    return isNullSentinel(retryCached) ? null : (R) retryCached;
                }
                continue;
            }
            try {
                // Double-Check：拿到锁后再次检查缓存，防止重复回源
                Object doubleChecked = redisCache.getCacheObject(cacheKey);
                if (doubleChecked != null) {
                    return isNullSentinel(doubleChecked) ? null : (R) doubleChecked;
                }
                R value = dbFallback.apply(id);
                if (value == null) {
                    redisCache.setCacheObject(cacheKey, NULL_SENTINEL, withRandomJitter(DEFAULT_NULL_TTL_SECONDS));
                    return null;
                }
                redisCache.setCacheObject(cacheKey, value, withRandomJitter(baseTtlSeconds));
                return value;
            } finally {
                redisLock.unLock(lockKey);
            }
        }

        // 重试耗尽兜底：尽量再读一次缓存，仍无则直接回源保证可用性
        Object fallbackCached = redisCache.getCacheObject(cacheKey);
        if (fallbackCached != null) {
            return isNullSentinel(fallbackCached) ? null : (R) fallbackCached;
        }
        return dbFallback.apply(id);
    }

    /**
     * 逻辑过期防击穿查询（高可用优先）。
     * 热点 Key 逻辑过期后仅允许一个线程在后台异步重建缓存，其余并发线程立即返回旧数据，不阻塞主链路。
     *
     * @param cacheKey           缓存 Key
     * @param lockKey            异步重建互斥锁 Key
     * @param id                 业务 ID
     * @param dbFallback         数据库回源函数
     * @param logicalTtlSeconds  逻辑过期秒数
     * @param physicalTtlSeconds 物理兜底过期秒数（应显著大于逻辑过期时间，防止冷数据永久驻留内存）
     * @param <R>                返回值类型
     * @param <ID>               业务 ID 类型
     * @return 查询结果
     */
    @SuppressWarnings("unchecked")
    public <R, ID> R queryWithLogicalExpire(String cacheKey, String lockKey, ID id,
                                            Function<ID, R> dbFallback,
                                            long logicalTtlSeconds, int physicalTtlSeconds) {
        Object cached = redisCache.getCacheObject(cacheKey);
        if (cached instanceof LogicalExpireData<?> wrapper) {
            R data = (R) wrapper.getData();
            if (!wrapper.isExpired(System.currentTimeMillis())) {
                return data;
            }
            // 已逻辑过期：非阻塞争抢重建锁，拿到锁后提交异步线程刷新缓存，当前请求立即返回旧值
            if (redisLock.lock(lockKey, ASYNC_REBUILD_LEASE_SECONDS)) {
                rebuildExecutor.submit(() -> {
                    try {
                        R refreshed = dbFallback.apply(id);
                        if (refreshed != null) {
                            setWithLogicalExpire(cacheKey, refreshed, logicalTtlSeconds, physicalTtlSeconds);
                        } else {
                            redisCache.setCacheObject(cacheKey, NULL_SENTINEL, withRandomJitter(DEFAULT_NULL_TTL_SECONDS));
                        }
                    } catch (Exception e) {
                        log.error("异步重建逻辑过期缓存失败, cacheKey={}", cacheKey, e);
                    } finally {
                        redisLock.unLock(lockKey);
                    }
                });
            }
            return data;
        }

        if (isNullSentinel(cached)) {
            return null;
        }

        // 冷启动未命中：通过互斥锁加载并写入逻辑过期包装
        boolean locked = redisLock.tryLock(lockKey, MUTEX_WAIT_MILLIS, MUTEX_LEASE_MILLIS, TimeUnit.MILLISECONDS);
        if (locked) {
            try {
                Object doubleChecked = redisCache.getCacheObject(cacheKey);
                if (doubleChecked instanceof LogicalExpireData<?> wrapper) {
                    return (R) wrapper.getData();
                }
                if (isNullSentinel(doubleChecked)) {
                    return null;
                }
                R loaded = dbFallback.apply(id);
                if (loaded == null) {
                    redisCache.setCacheObject(cacheKey, NULL_SENTINEL, withRandomJitter(DEFAULT_NULL_TTL_SECONDS));
                    return null;
                }
                setWithLogicalExpire(cacheKey, loaded, logicalTtlSeconds, physicalTtlSeconds);
                return loaded;
            } finally {
                redisLock.unLock(lockKey);
            }
        }
        return dbFallback.apply(id);
    }

    /**
     * 写入带逻辑过期时间的缓存对象（同时叠加物理兜底随机 TTL）。
     */
    public <T> void setWithLogicalExpire(String cacheKey, T value, long logicalTtlSeconds, int physicalTtlSeconds) {
        long expireAtMillis = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(Math.max(1L, logicalTtlSeconds));
        int safePhysicalTtl = Math.max(physicalTtlSeconds, (int) logicalTtlSeconds + 60);
        redisCache.setCacheObject(cacheKey, new LogicalExpireData<>(value, expireAtMillis),
                withRandomJitter(safePhysicalTtl));
    }

    /**
     * 删除缓存。
     */
    public void evict(String cacheKey) {
        redisCache.deleteObject(cacheKey);
    }

    /**
     * 为基础 TTL 叠加 0%~15% 随机抖动，防止批量缓存同时失效引发雪崩。
     *
     * @param baseSeconds 基础秒数
     * @return 叠加随机抖动后的过期秒数
     */
    public int withRandomJitter(int baseSeconds) {
        if (baseSeconds <= 0) {
            return DEFAULT_NULL_TTL_SECONDS;
        }
        int maxJitter = Math.max(1, (int) Math.ceil(baseSeconds * 0.15));
        return baseSeconds + ThreadLocalRandom.current().nextInt(maxJitter + 1);
    }

    private boolean isNullSentinel(Object cached) {
        return NULL_SENTINEL.equals(cached);
    }

    @PreDestroy
    public void shutdown() {
        rebuildExecutor.shutdown();
    }
}
