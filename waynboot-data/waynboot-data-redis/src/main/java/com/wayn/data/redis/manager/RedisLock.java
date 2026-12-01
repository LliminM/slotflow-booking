package com.wayn.data.redis.manager;

import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 基于 Redisson 的生产级分布式锁。
 *
 * <p>重构替换了原底座手写 Lua 锁中存在的 4 个真实生产隐患：
 * <ol>
 *   <li>原代码将 timeout*1000（毫秒）传入 Redis {@code expire}（秒），导致 30 秒锁实际长达 8.3 小时；</li>
 *   <li>原代码每次加锁新建独立 {@code SingleThreadScheduledExecutor} 做 WatchDog，高并发下引发线程泄漏；</li>
 *   <li>原代码 {@code ThreadLocal} 未在解锁时清理，线程池复用场景下存在内存泄漏和标识串用；</li>
 *   <li>原代码未基于 Hash 维护重入计数，假可重入导致内层解锁直接删除外层锁。</li>
 * </ol>
 *
 * <p>基于 Redisson {@code RLock} 统一获得 Hash 可重入、Netty 时间轮 WatchDog 自动续期（默认 30s 每 10s 续期）
 * 与 Lua 原子加解锁保障，并保持对原 {@code TradeLockSupport} 及所有业务调用方的向后兼容。
 */
@Slf4j
@Component
public class RedisLock {

    /**
     * 默认 WatchDog 租约时间（秒）
     */
    public static final Integer DEFAULT_TIME_OUT = 30;

    private final RedissonClient redissonClient;

    public RedisLock(RedissonClient redissonClient) {
        this.redissonClient = redissonClient;
    }

    /**
     * 非阻塞加锁，不指定过期时间时启用 Redisson WatchDog 自动续期。
     *
     * @param key 锁 Key
     * @return true=加锁成功；false=加锁失败
     */
    public boolean lock(String key) {
        return lock(key, null);
    }

    /**
     * 非阻塞加锁。
     *
     * @param key     锁 Key
     * @param timeout 租约过期时间（单位：秒）；传入 null 或 <= 0 时启用 Redisson WatchDog 自动续期
     * @return true=加锁成功；false=加锁失败
     */
    public boolean lock(String key, Integer timeout) {
        RLock rLock = redissonClient.getLock(key);
        try {
            if (timeout == null || timeout <= 0) {
                return rLock.tryLock();
            }
            return rLock.tryLock(0, timeout, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("获取分布式锁被中断, key={}", key, e);
            return false;
        }
    }

    /**
     * 可等待分布式锁获取。
     *
     * @param key       锁 Key
     * @param waitTime  最大等待时间
     * @param leaseTime 租约时间（<= 0 时启用 WatchDog 自动续期）
     * @param unit      时间单位
     * @return true=加锁成功；false=超时未获取到锁
     */
    public boolean tryLock(String key, long waitTime, long leaseTime, TimeUnit unit) {
        RLock rLock = redissonClient.getLock(key);
        try {
            if (leaseTime <= 0) {
                return rLock.tryLock(waitTime, unit);
            }
            return rLock.tryLock(waitTime, leaseTime, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("等待获取分布式锁被中断, key={}", key, e);
            return false;
        }
    }

    /**
     * 安全释放锁：仅当当前线程持有该锁时释放，避免误删他人锁或抛出 IllegalMonitorStateException。
     *
     * @param key 锁 Key
     * @return true=当前线程已释放；false=当前线程未持有该锁
     */
    public boolean unLock(final String key) {
        RLock rLock = redissonClient.getLock(key);
        if (rLock.isHeldByCurrentThread()) {
            rLock.unlock();
            return true;
        }
        return false;
    }

    /**
     * 判断锁当前是否处于被占用状态。
     *
     * @param key 锁 Key
     * @return true=已加锁
     */
    public boolean isLocked(final String key) {
        return redissonClient.getLock(key).isLocked();
    }
}
