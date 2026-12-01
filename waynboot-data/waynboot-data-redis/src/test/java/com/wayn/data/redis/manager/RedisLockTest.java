package com.wayn.data.redis.manager;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Redisson 分布式锁封装单元测试。
 */
@ExtendWith(MockitoExtension.class)
class RedisLockTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock rLock;

    @Test
    void lockWithoutTimeoutEnablesWatchDog() {
        RedisLock redisLock = new RedisLock(redissonClient);
        when(redissonClient.getLock("slot:lock:1")).thenReturn(rLock);
        when(rLock.tryLock()).thenReturn(true);

        assertTrue(redisLock.lock("slot:lock:1"));
        verify(rLock).tryLock();
    }

    @Test
    void lockWithTimeoutUsesSecondsUnit() throws InterruptedException {
        RedisLock redisLock = new RedisLock(redissonClient);
        when(redissonClient.getLock("slot:lock:2")).thenReturn(rLock);
        when(rLock.tryLock(0, 5, TimeUnit.SECONDS)).thenReturn(true);

        assertTrue(redisLock.lock("slot:lock:2", 5));
        verify(rLock).tryLock(0, 5, TimeUnit.SECONDS);
    }

    @Test
    void unlockOnlyUnlocksWhenHeldByCurrentThread() {
        RedisLock redisLock = new RedisLock(redissonClient);
        when(redissonClient.getLock("slot:lock:3")).thenReturn(rLock);
        when(rLock.isHeldByCurrentThread()).thenReturn(false);

        assertFalse(redisLock.unLock("slot:lock:3"));
        verify(rLock, never()).unlock();

        when(rLock.isHeldByCurrentThread()).thenReturn(true);
        assertTrue(redisLock.unLock("slot:lock:3"));
        verify(rLock).unlock();
    }
}
