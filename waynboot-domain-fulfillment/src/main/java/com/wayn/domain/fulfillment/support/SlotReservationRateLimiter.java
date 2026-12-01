package com.wayn.domain.fulfillment.support;

import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 热门门店时段预约双层令牌桶限流器。
 * 第一层按时段（slotId）总入口削峰，第二层按用户（userId + slotId）维度防刷。
 * Redis 异常时平滑放行，交由 MySQL 条件更新兜底可用性。
 */
@Slf4j
@Component
@AllArgsConstructor
public class SlotReservationRateLimiter {

    static final int SLOT_BUCKET_CAPACITY = 300;
    static final int SLOT_BUCKET_REFILL_RATE = 300;
    static final int USER_BUCKET_CAPACITY = 3;
    static final int USER_BUCKET_REFILL_RATE = 3;
    static final int PERMIT = 1;
    static final long ALLOWED = 1L;

    private final RedisCache redisCache;

    public boolean allowReserve(Long slotId, Long userId) {
        try {
            Long slotAllowed = redisCache.luaTokenBucket(
                    RedisKeyEnum.SLOT_RESERVE_BUCKET.getKey(slotId),
                    SLOT_BUCKET_CAPACITY,
                    SLOT_BUCKET_REFILL_RATE,
                    PERMIT);
            if (slotAllowed == null || slotAllowed != ALLOWED) {
                return false;
            }
            Long userAllowed = redisCache.luaTokenBucket(
                    RedisKeyEnum.USER_RESERVE_BUCKET.getKey(slotId + ":" + userId),
                    USER_BUCKET_CAPACITY,
                    USER_BUCKET_REFILL_RATE,
                    PERMIT);
            return userAllowed != null && userAllowed == ALLOWED;
        } catch (Exception e) {
            log.warn("预约令牌桶限流执行异常，平滑放行降级到数据库兜底, slotId={}, userId={}", slotId, userId, e);
            return true;
        }
    }
}
