package com.wayn.data.redis.manager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;

import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 缓存治理组件单元测试：覆盖防穿透、互斥防击穿、逻辑过期异步重建与 TTL 抖动。
 */
@ExtendWith(MockitoExtension.class)
class CacheGuardClientTest {

    @Mock
    private RedisCache redisCache;
    @Mock
    private RedisLock redisLock;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RBloomFilter<String> bloomFilter;

    @Test
    void queryWithMutexBlocksPenetrationViaBloomFilter() {
        CacheGuardClient client = new CacheGuardClient(redisCache, redisLock, redissonClient, new DirectExecutor());
        when(redissonClient.<String>getBloomFilter("bloom:store")).thenReturn(bloomFilter);
        when(bloomFilter.isExists()).thenReturn(true);
        when(bloomFilter.contains("999999")).thenReturn(false);

        AtomicInteger dbCalls = new AtomicInteger();
        String result = client.queryWithMutex("store:999999", "lock:store:999999", "bloom:store",
                999999L, id -> {
                    dbCalls.incrementAndGet();
                    return "should-not-load";
                }, 300);

        assertNull(result);
        assertEquals(0, dbCalls.get());
        verify(redisCache, never()).getCacheObject(any());
    }

    @Test
    void queryWithMutexCachesNullSentinelWhenDatabaseReturnsNull() {
        CacheGuardClient client = new CacheGuardClient(redisCache, redisLock, redissonClient, new DirectExecutor());
        when(redisCache.getCacheObject("store:404")).thenReturn(null, null);
        when(redisLock.tryLock(eq("lock:store:404"), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);

        String result = client.queryWithMutex("store:404", "lock:store:404", null,
                404L, id -> null, 300);

        assertNull(result);
        verify(redisCache).setCacheObject(eq("store:404"), eq(CacheGuardClient.NULL_SENTINEL), anyInt());
        verify(redisLock).unLock("lock:store:404");
    }

    @Test
    void queryWithLogicalExpireReturnsStaleValueAndRebuildsAsync() {
        CacheGuardClient client = new CacheGuardClient(redisCache, redisLock, redissonClient, new DirectExecutor());
        LogicalExpireData<String> stale = new LogicalExpireData<>("old-data", System.currentTimeMillis() - 1_000L);
        when(redisCache.getCacheObject("slot:static:1")).thenReturn(stale);
        when(redisLock.lock("lock:slot:static:1", 10)).thenReturn(true);

        String result = client.queryWithLogicalExpire("slot:static:1", "lock:slot:static:1",
                1L, id -> "fresh-data", 60L, 600);

        assertEquals("old-data", result);
        verify(redisCache).setCacheObject(eq("slot:static:1"), any(LogicalExpireData.class), anyInt());
        verify(redisLock).unLock("lock:slot:static:1");
    }

    @Test
    void withRandomJitterAddsNonNegativeOffsetWithinFifteenPercent() {
        CacheGuardClient client = new CacheGuardClient(redisCache, redisLock, redissonClient, new DirectExecutor());
        for (int i = 0; i < 50; i++) {
            int jittered = client.withRandomJitter(300);
            assertTrue(jittered >= 300 && jittered <= 345);
        }
    }

    private static final class DirectExecutor extends AbstractExecutorService {
        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }

        @Override
        public void execute(Runnable command) {
            command.run();
        }
    }
}
