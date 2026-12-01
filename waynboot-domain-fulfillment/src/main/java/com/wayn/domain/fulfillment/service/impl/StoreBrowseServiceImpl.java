package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.CacheGuardClient;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.request.NearbyStoreQueryReqVO;
import com.wayn.domain.api.fulfillment.response.NearbyStoreResVO;
import com.wayn.domain.api.fulfillment.response.StoreSlotItemResVO;
import com.wayn.domain.api.fulfillment.response.StoreSlotsDetailResVO;
import com.wayn.domain.api.fulfillment.service.IStoreBrowseService;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.domain.fulfillment.support.StoreSlotStaticCacheItem;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 顾客端门店发现与分时余量查询服务实现。
 *
 * <ul>
 *   <li><b>附近有空位门店</b>：使用 Redis GEO 按距离召回候选门店，再用 Redis Pipeline 批量拉取目标日期时段余量，消除循环 RTT；</li>
 *   <li><b>门店分时查询（动静分离）</b>：门店档案走布隆+互斥锁缓存，时段静态结构走逻辑过期+异步重建防击穿，实时剩余名额走独立计数器 Pipeline 合并；</li>
 *   <li><b>门店访问热度</b>：基于 Redis HyperLogLog 低内存统计单门店每日独立访客 UV。</li>
 * </ul>
 */
@Slf4j
@Service
@AllArgsConstructor
public class StoreBrowseServiceImpl implements IStoreBrowseService {

    private static final int GEO_CANDIDATE_LIMIT = 200;
    private static final long SLOT_STATIC_LOGICAL_TTL_SECONDS = 60L;
    private static final int SLOT_STATIC_PHYSICAL_TTL_SECONDS = 600;
    private static final DateTimeFormatter UV_DATE_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    private final ShopStoreMapper shopStoreMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final ShopPackageEntitlementMapper entitlementMapper;
    private final RedisCache redisCache;
    private final CacheGuardClient cacheGuardClient;
    private final StoreCacheSyncSupport storeCacheSyncSupport;

    @Override
    public IPage<NearbyStoreResVO> searchNearbyStores(NearbyStoreQueryReqVO query, Long currentUserId) {
        if (query == null || query.getLongitude() == null || query.getLatitude() == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "请提供当前位置经纬度");
        }
        int pageNum = query.getPageNum() == null || query.getPageNum() <= 0 ? 1 : query.getPageNum();
        int pageSize = query.getPageSize() == null || query.getPageSize() <= 0 ? 10 : Math.min(query.getPageSize(), 50);
        double radiusKm = query.getRadiusKm() == null || query.getRadiusKm() <= 0 ? 10.0 : Math.min(query.getRadiusKm(), 100.0);
        LocalDate targetDate = query.getDate() == null ? LocalDate.now() : query.getDate();

        Set<Long> allowedStoreIds = resolveEntitlementAllowedStores(query.getEntitlementId(), currentUserId);

        GeoResults<RedisGeoCommands.GeoLocation<Object>> geoResults = redisCache.geoSearchByRadius(
                RedisKeyEnum.STORE_GEO_KEY.getKey(),
                query.getLongitude(),
                query.getLatitude(),
                radiusKm,
                GEO_CANDIDATE_LIMIT);

        if (geoResults == null || CollectionUtils.isEmpty(geoResults.getContent())) {
            return new Page<>(pageNum, pageSize, 0);
        }

        // 保持 GEO 返回的距离升序
        Map<Long, Double> storeDistanceMap = new LinkedHashMap<>();
        for (GeoResult<RedisGeoCommands.GeoLocation<Object>> geoResult : geoResults.getContent()) {
            if (geoResult == null || geoResult.getContent() == null || geoResult.getContent().getName() == null) {
                continue;
            }
            Long storeId = parseLongSafely(geoResult.getContent().getName());
            if (storeId == null) {
                continue;
            }
            if (allowedStoreIds != null && !allowedStoreIds.contains(storeId)) {
                continue;
            }
            double distKm = geoResult.getDistance() == null ? 0.0 : round2(geoResult.getDistance().getValue());
            storeDistanceMap.put(storeId, distKm);
        }

        if (storeDistanceMap.isEmpty()) {
            return new Page<>(pageNum, pageSize, 0);
        }

        List<Long> candidateStoreIds = new ArrayList<>(storeDistanceMap.keySet());
        Map<Long, ShopStore> activeStoreMap = shopStoreMapper.selectBatchIds(candidateStoreIds).stream()
                .filter(s -> s != null && !Boolean.TRUE.equals(s.getDelFlag()) && Objects.equals(s.getStatus(), 1))
                .collect(Collectors.toMap(ShopStore::getId, Function.identity(), (first, ignored) -> first));

        if (activeStoreMap.isEmpty()) {
            return new Page<>(pageNum, pageSize, 0);
        }

        // 批量查出候选门店在目标日期的所有开放时段，再一次 Redis Pipeline 拉回所有实时余量
        List<ShopStoreSlot> dateSlots = slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .in(ShopStoreSlot::getStoreId, activeStoreMap.keySet())
                .eq(ShopStoreSlot::getSlotDate, targetDate)
                .eq(ShopStoreSlot::getStatus, 1));

        Map<Long, Integer> remainMap = batchLoadSlotRemainsViaPipeline(dateSlots);
        LocalDateTime now = LocalDateTime.now();

        Map<Long, List<ShopStoreSlot>> storeSlotsGroup = dateSlots.stream()
                .collect(Collectors.groupingBy(ShopStoreSlot::getStoreId));

        List<NearbyStoreResVO> allMatched = new ArrayList<>();
        for (Map.Entry<Long, Double> entry : storeDistanceMap.entrySet()) {
            ShopStore store = activeStoreMap.get(entry.getKey());
            if (store == null) {
                continue;
            }
            List<ShopStoreSlot> slots = storeSlotsGroup.getOrDefault(store.getId(), Collections.emptyList());
            int totalRemain = 0;
            int availableSlots = 0;
            for (ShopStoreSlot slot : slots) {
                if (isSlotPastStart(slot.getSlotDate(), slot.getStartTime(), now)) {
                    continue;
                }
                int remain = remainMap.getOrDefault(slot.getId(), slot.remainCapacity());
                if (remain > 0) {
                    totalRemain += remain;
                    availableSlots++;
                }
            }
            boolean hasAvailable = availableSlots > 0;
            if (Boolean.TRUE.equals(query.getOnlyAvailable()) && !hasAvailable) {
                continue;
            }
            allMatched.add(buildNearbyStoreVO(store, entry.getValue(), targetDate, totalRemain, availableSlots, hasAvailable));
        }

        int total = allMatched.size();
        int fromIndex = Math.min((pageNum - 1) * pageSize, total);
        int toIndex = Math.min(fromIndex + pageSize, total);
        Page<NearbyStoreResVO> page = new Page<>(pageNum, pageSize, total);
        page.setRecords(allMatched.subList(fromIndex, toIndex));
        return page;
    }

    @Override
    public ShopStore getStoreDetailCached(Long storeId, String visitorKey) {
        if (storeId == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "门店ID不能为空");
        }
        ShopStore store = cacheGuardClient.queryWithMutex(
                RedisKeyEnum.STORE_STATIC_CACHE.getKey(storeId),
                RedisKeyEnum.STORE_STATIC_LOCK.getKey(storeId),
                RedisKeyEnum.STORE_BLOOM_FILTER.getKey(),
                storeId,
                id -> shopStoreMapper.selectOne(Wrappers.lambdaQuery(ShopStore.class)
                        .eq(ShopStore::getId, id)
                        .eq(ShopStore::getDelFlag, false)
                        .eq(ShopStore::getStatus, 1)),
                RedisKeyEnum.STORE_STATIC_CACHE.getExpireSecond());
        if (store == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "门店不存在或已停业");
        }
        recordStoreDailyUv(storeId, visitorKey);
        return store;
    }

    @Override
    public StoreSlotsDetailResVO getStoreSlots(Long storeId, LocalDate slotDate, String visitorKey) {
        LocalDate targetDate = slotDate == null ? LocalDate.now() : slotDate;
        // 1. 静态门店档案（布隆防穿透 + 互斥锁防击穿 + HLL UV 统计）
        ShopStore store = getStoreDetailCached(storeId, visitorKey);

        // 2. 静态时段结构（逻辑过期 + 异步重建防热门时段页击穿）
        String storeDateKey = storeId + ":" + targetDate;
        List<StoreSlotStaticCacheItem> staticSlots = cacheGuardClient.queryWithLogicalExpire(
                RedisKeyEnum.STORE_SLOTS_STATIC_CACHE.getKey(storeDateKey),
                RedisKeyEnum.STORE_SLOTS_STATIC_LOCK.getKey(storeDateKey),
                storeDateKey,
                key -> loadStaticSlotsFromDb(storeId, targetDate),
                SLOT_STATIC_LOGICAL_TTL_SECONDS,
                SLOT_STATIC_PHYSICAL_TTL_SECONDS);

        if (CollectionUtils.isEmpty(staticSlots)) {
            StoreSlotsDetailResVO emptyVO = new StoreSlotsDetailResVO();
            emptyVO.setStore(store);
            emptyVO.setSlotDate(targetDate);
            emptyVO.setDailyUv(getStoreDailyUv(storeId));
            emptyVO.setSlots(Collections.emptyList());
            return emptyVO;
        }

        // 3. 动态剩余名额（Redis Pipeline 批量读取，缺失项回源 DB 并自动回填快照）
        Map<Long, Integer> remainMap = batchLoadStaticSlotRemains(staticSlots);
        LocalDateTime now = LocalDateTime.now();

        List<StoreSlotItemResVO> items = new ArrayList<>(staticSlots.size());
        for (StoreSlotStaticCacheItem staticItem : staticSlots) {
            int remain = remainMap.getOrDefault(staticItem.getSlotId(), 0);
            boolean open = Objects.equals(staticItem.getStatus(), 1);
            boolean notStarted = !isSlotPastStart(staticItem.getSlotDate(), staticItem.getStartTime(), now);

            StoreSlotItemResVO vo = new StoreSlotItemResVO();
            vo.setSlotId(staticItem.getSlotId());
            vo.setStoreId(staticItem.getStoreId());
            vo.setSlotDate(staticItem.getSlotDate());
            vo.setSlotCode(staticItem.getSlotCode());
            vo.setSlotName(staticItem.getSlotName());
            vo.setStartTime(staticItem.getStartTime());
            vo.setEndTime(staticItem.getEndTime());
            vo.setTotalCapacity(staticItem.getTotalCapacity());
            vo.setRemainCapacity(open ? Math.max(0, remain) : 0);
            vo.setStatus(staticItem.getStatus());
            vo.setBookable(open && notStarted && remain > 0);
            vo.setWaitlistAllowed(open && notStarted && remain <= 0);
            items.add(vo);
        }

        StoreSlotsDetailResVO result = new StoreSlotsDetailResVO();
        result.setStore(store);
        result.setSlotDate(targetDate);
        result.setDailyUv(getStoreDailyUv(storeId));
        result.setSlots(items);
        return result;
    }

    private List<StoreSlotStaticCacheItem> loadStaticSlotsFromDb(Long storeId, LocalDate targetDate) {
        List<ShopStoreSlot> slots = slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .eq(ShopStoreSlot::getStoreId, storeId)
                .eq(ShopStoreSlot::getSlotDate, targetDate)
                .orderByAsc(ShopStoreSlot::getStartTime));
        if (CollectionUtils.isEmpty(slots)) {
            return Collections.emptyList();
        }
        return slots.stream().map(StoreSlotStaticCacheItem::fromEntity).toList();
    }

    private Map<Long, Integer> batchLoadSlotRemainsViaPipeline(List<ShopStoreSlot> slots) {
        if (CollectionUtils.isEmpty(slots)) {
            return Collections.emptyMap();
        }
        List<String> keys = slots.stream()
                .map(slot -> RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(slot.getId()))
                .toList();
        List<Object> values = redisCache.pipelineGetObjects(keys);
        Map<Long, Integer> remainMap = new HashMap<>(slots.size());
        for (int i = 0; i < slots.size(); i++) {
            ShopStoreSlot slot = slots.get(i);
            Object raw = (values != null && i < values.size()) ? values.get(i) : null;
            Integer parsed = parseIntSafely(raw);
            remainMap.put(slot.getId(), parsed != null ? Math.max(0, parsed) : slot.remainCapacity());
        }
        return remainMap;
    }

    private Map<Long, Integer> batchLoadStaticSlotRemains(List<StoreSlotStaticCacheItem> staticSlots) {
        List<String> keys = staticSlots.stream()
                .map(item -> RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(item.getSlotId()))
                .toList();
        List<Object> values = redisCache.pipelineGetObjects(keys);
        Map<Long, Integer> remainMap = new HashMap<>(staticSlots.size());
        List<Long> missingSlotIds = new ArrayList<>();
        for (int i = 0; i < staticSlots.size(); i++) {
            Long slotId = staticSlots.get(i).getSlotId();
            Object raw = (values != null && i < values.size()) ? values.get(i) : null;
            Integer parsed = parseIntSafely(raw);
            if (parsed != null) {
                remainMap.put(slotId, Math.max(0, parsed));
            } else {
                missingSlotIds.add(slotId);
            }
        }
        if (!missingSlotIds.isEmpty()) {
            List<ShopStoreSlot> dbSlots = slotMapper.selectBatchIds(missingSlotIds);
            for (ShopStoreSlot dbSlot : dbSlots) {
                storeCacheSyncSupport.syncSlotRemainCounter(dbSlot);
                remainMap.put(dbSlot.getId(), Objects.equals(dbSlot.getStatus(), 1) ? dbSlot.remainCapacity() : 0);
            }
        }
        return remainMap;
    }

    private Set<Long> resolveEntitlementAllowedStores(Long entitlementId, Long currentUserId) {
        if (entitlementId == null) {
            return null;
        }
        ShopPackageEntitlement ent = entitlementMapper.selectById(entitlementId);
        if (ent == null || (currentUserId != null && !Objects.equals(ent.getUserId(), currentUserId))) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "套餐权益不存在或无权使用");
        }
        if (StringUtils.isBlank(ent.getApplicableStoreIds())) {
            return null;
        }
        return Arrays.stream(ent.getApplicableStoreIds().split(","))
                .map(String::trim)
                .filter(StringUtils::isNotBlank)
                .map(Long::valueOf)
                .collect(Collectors.toSet());
    }

    private void recordStoreDailyUv(Long storeId, String visitorKey) {
        if (storeId == null || StringUtils.isBlank(visitorKey)) {
            return;
        }
        try {
            String uvKey = buildStoreDailyUvKey(storeId);
            redisCache.pfAdd(uvKey, visitorKey);
            redisCache.expire(uvKey, RedisKeyEnum.STORE_DAILY_UV_HLL.getExpireSecond());
        } catch (Exception e) {
            log.warn("记录门店日 UV 失败（不影响主流程）, storeId={}", storeId, e);
        }
    }

    private Long getStoreDailyUv(Long storeId) {
        try {
            Long count = redisCache.pfCount(buildStoreDailyUvKey(storeId));
            return count == null ? 0L : count;
        } catch (Exception e) {
            return 0L;
        }
    }

    private String buildStoreDailyUvKey(Long storeId) {
        return RedisKeyEnum.STORE_DAILY_UV_HLL.getKey(storeId + ":" + LocalDate.now().format(UV_DATE_FORMATTER));
    }

    private boolean isSlotPastStart(LocalDate date, java.time.LocalTime startTime, LocalDateTime now) {
        if (date == null || startTime == null) {
            return false;
        }
        return LocalDateTime.of(date, startTime).isBefore(now);
    }

    private NearbyStoreResVO buildNearbyStoreVO(ShopStore store, double distanceKm, LocalDate targetDate,
                                                int totalRemain, int availableSlots, boolean hasAvailable) {
        NearbyStoreResVO vo = new NearbyStoreResVO();
        vo.setStoreId(store.getId());
        vo.setStoreCode(store.getStoreCode());
        vo.setName(store.getName());
        vo.setCity(store.getCity());
        vo.setAddress(store.getAddress());
        vo.setPhone(store.getPhone());
        vo.setLongitude(store.getLongitude());
        vo.setLatitude(store.getLatitude());
        vo.setBusinessHours(store.getBusinessHours());
        vo.setDistanceKm(distanceKm);
        vo.setTargetDate(targetDate);
        vo.setTotalRemainCapacity(totalRemain);
        vo.setAvailableSlotCount(availableSlots);
        vo.setHasAvailableSlot(hasAvailable);
        return vo;
    }

    private Long parseLongSafely(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(raw).replace("\"", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer parseIntSafely(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.valueOf(String.valueOf(raw).replace("\"", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private double round2(double val) {
        return BigDecimal.valueOf(val).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
