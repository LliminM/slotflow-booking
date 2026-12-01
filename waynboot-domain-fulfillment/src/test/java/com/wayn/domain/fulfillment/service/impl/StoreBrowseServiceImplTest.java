package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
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
import com.wayn.domain.api.fulfillment.response.StoreSlotsDetailResVO;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.domain.fulfillment.support.StoreSlotStaticCacheItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StoreBrowseServiceImplTest {

    @Mock
    private ShopStoreMapper shopStoreMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private RedisCache redisCache;
    @Mock
    private CacheGuardClient cacheGuardClient;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @InjectMocks
    private StoreBrowseServiceImpl service;

    @Test
    void searchNearbyStoresCombinesGeoDistanceWithPipelineRemainAndFiltersOnlyAvailable() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(10L);
        ent.setUserId(7L);
        ent.setApplicableStoreIds("1,2");
        when(entitlementMapper.selectById(10L)).thenReturn(ent);

        GeoResult<RedisGeoCommands.GeoLocation<Object>> r1 = new GeoResult<>(
                new RedisGeoCommands.GeoLocation<>("1", new Point(120.21, 30.25)),
                new Distance(1.23, Metrics.KILOMETERS));
        GeoResult<RedisGeoCommands.GeoLocation<Object>> r2 = new GeoResult<>(
                new RedisGeoCommands.GeoLocation<>("2", new Point(120.16, 30.25)),
                new Distance(3.45, Metrics.KILOMETERS));
        when(redisCache.geoSearchByRadius(eq(RedisKeyEnum.STORE_GEO_KEY.getKey()), anyDouble(), anyDouble(), anyDouble(), anyLong()))
                .thenReturn(new GeoResults<>(List.of(r1, r2)));

        ShopStore s1 = new ShopStore();
        s1.setId(1L);
        s1.setName("万象城店");
        s1.setStatus(1);
        s1.setDelFlag(false);
        ShopStore s2 = new ShopStore();
        s2.setId(2L);
        s2.setName("银泰店");
        s2.setStatus(1);
        s2.setDelFlag(false);
        when(shopStoreMapper.selectBatchIds(anyList())).thenReturn(List.of(s1, s2));

        ShopStoreSlot slot1 = new ShopStoreSlot();
        slot1.setId(101L);
        slot1.setStoreId(1L);
        slot1.setSlotDate(tomorrow);
        slot1.setStartTime(LocalTime.of(19, 0));
        slot1.setTotalCapacity(20);
        slot1.setBookedCount(20);
        slot1.setStatus(1);

        ShopStoreSlot slot2 = new ShopStoreSlot();
        slot2.setId(201L);
        slot2.setStoreId(2L);
        slot2.setSlotDate(tomorrow);
        slot2.setStartTime(LocalTime.of(19, 0));
        slot2.setTotalCapacity(20);
        slot2.setBookedCount(15);
        slot2.setStatus(1);
        when(slotMapper.selectList(any())).thenReturn(List.of(slot1, slot2));
        // Pipeline 返回：门店1已约满(0)，门店2还剩5个位
        when(redisCache.pipelineGetObjects(anyList())).thenReturn(List.of(0, 5));

        NearbyStoreQueryReqVO query = new NearbyStoreQueryReqVO();
        query.setLongitude(120.20);
        query.setLatitude(30.25);
        query.setDate(tomorrow);
        query.setEntitlementId(10L);
        query.setOnlyAvailable(true);

        IPage<NearbyStoreResVO> page = service.searchNearbyStores(query, 7L);

        assertEquals(1, page.getTotal());
        NearbyStoreResVO only = page.getRecords().get(0);
        assertEquals(2L, only.getStoreId());
        assertEquals(5, only.getTotalRemainCapacity());
        assertEquals(3.45, only.getDistanceKm());
        assertTrue(only.getHasAvailableSlot());
    }

    @Test
    void getStoreSlotsSeparatesStaticAndDynamicCacheAndRecordsHyperLogLogUv() {
        LocalDate tomorrow = LocalDate.now().plusDays(1);
        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城店");
        when(cacheGuardClient.queryWithMutex(anyString(), anyString(), anyString(), eq(1L), any(), anyInt()))
                .thenReturn(store);

        StoreSlotStaticCacheItem item1 = new StoreSlotStaticCacheItem(
                101L, 1L, tomorrow, "DINNER_1730", "晚市早场", LocalTime.of(17, 30), LocalTime.of(19, 0), 20, 1);
        StoreSlotStaticCacheItem item2 = new StoreSlotStaticCacheItem(
                102L, 1L, tomorrow, "DINNER_1900", "晚市黄金档", LocalTime.of(19, 0), LocalTime.of(20, 30), 20, 1);
        when(cacheGuardClient.queryWithLogicalExpire(anyString(), anyString(), anyString(), any(), anyLong(), anyInt()))
                .thenReturn(List.of(item1, item2));
        when(redisCache.pipelineGetObjects(anyList())).thenReturn(List.of(4, 0));
        when(redisCache.pfCount(anyString())).thenReturn(328L);

        StoreSlotsDetailResVO detail = service.getStoreSlots(1L, tomorrow, "U:88");

        assertEquals(328L, detail.getDailyUv());
        assertEquals(2, detail.getSlots().size());
        assertTrue(detail.getSlots().get(0).getBookable());
        assertFalse(detail.getSlots().get(0).getWaitlistAllowed());
        assertFalse(detail.getSlots().get(1).getBookable());
        assertTrue(detail.getSlots().get(1).getWaitlistAllowed());
        verify(redisCache).pfAdd(anyString(), eq("U:88"));
    }
}
