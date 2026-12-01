package com.wayn.domain.fulfillment.support;

import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.CacheGuardClient;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 门店与时段缓存/GEO/布隆过滤器同步支撑组件。
 * 集中收敛门店地理坐标、布隆过滤器防穿透集合、静态缓存失效及动态时段剩余名额快照同步。
 */
@Slf4j
@Component
@AllArgsConstructor
public class StoreCacheSyncSupport {

    private static final long STORE_BLOOM_EXPECTED = 10_000L;
    private static final double STORE_BLOOM_FPP = 0.01;
    private static final int STORE_ACTIVE_STATUS = 1;
    private static final int SLOT_OPEN_STATUS = 1;

    private final RedisCache redisCache;
    private final CacheGuardClient cacheGuardClient;

    public void initStoreBloomFilter() {
        cacheGuardClient.initBloomFilter(RedisKeyEnum.STORE_BLOOM_FILTER.getKey(), STORE_BLOOM_EXPECTED, STORE_BLOOM_FPP);
    }

    /**
     * 门店新增/编辑/启停后同步 Redis GEO、布隆过滤器与静态详情缓存。
     */
    public void syncStoreToRedis(ShopStore store) {
        if (store == null || store.getId() == null) {
            return;
        }
        String storeMember = String.valueOf(store.getId());
        boolean active = Objects.equals(store.getStatus(), STORE_ACTIVE_STATUS)
                && !Boolean.TRUE.equals(store.getDelFlag());
        if (active && store.getLongitude() != null && store.getLatitude() != null) {
            redisCache.geoAdd(RedisKeyEnum.STORE_GEO_KEY.getKey(),
                    store.getLongitude().doubleValue(),
                    store.getLatitude().doubleValue(),
                    storeMember);
            cacheGuardClient.addToBloomFilter(RedisKeyEnum.STORE_BLOOM_FILTER.getKey(), store.getId());
        } else {
            redisCache.geoRemove(RedisKeyEnum.STORE_GEO_KEY.getKey(), storeMember);
        }
        cacheGuardClient.evict(RedisKeyEnum.STORE_STATIC_CACHE.getKey(store.getId()));
    }

    /**
     * 门店逻辑删除后清理 GEO 坐标与静态缓存。
     */
    public void removeStoreFromRedis(Long storeId) {
        if (storeId == null) {
            return;
        }
        redisCache.geoRemove(RedisKeyEnum.STORE_GEO_KEY.getKey(), String.valueOf(storeId));
        cacheGuardClient.evict(RedisKeyEnum.STORE_STATIC_CACHE.getKey(storeId));
    }

    /**
     * 将单个门店时段的最新剩余名额同步至 Redis 计数器快照。
     * 时段关停时写入 0，确保并发入口立即拦截。
     */
    public void syncSlotRemainCounter(ShopStoreSlot slot) {
        if (slot == null || slot.getId() == null) {
            return;
        }
        int remain = Objects.equals(slot.getStatus(), SLOT_OPEN_STATUS) ? slot.remainCapacity() : 0;
        redisCache.setCacheObject(
                RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(slot.getId()),
                remain,
                cacheGuardClient.withRandomJitter(RedisKeyEnum.SLOT_REMAIN_COUNTER.getExpireSecond()));
    }

    /**
     * 失效指定门店某一天的时段静态结构缓存。
     */
    public void evictStoreDateSlotsStaticCache(Long storeId, LocalDate slotDate) {
        if (storeId == null || slotDate == null) {
            return;
        }
        cacheGuardClient.evict(RedisKeyEnum.STORE_SLOTS_STATIC_CACHE.getKey(storeId + ":" + slotDate));
    }
}
