package com.wayn.domain.fulfillment.service.impl;

import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.response.FulfillmentDashboardResVO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FulfillmentDashboardServiceImplTest {

    @Mock
    private ShopStoreMapper storeMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private RedisCache redisCache;
    @InjectMocks
    private FulfillmentDashboardServiceImpl service;

    @Test
    void getOverviewAggregatesRatesHyperLogLogUvAndHotSlotAlerts() {
        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城旗舰店");
        when(storeMapper.selectList(any())).thenReturn(List.of(store));

        ShopPackageEntitlement e1 = new ShopPackageEntitlement();
        e1.setGoodsId(100L);
        e1.setGoodsName("双人招牌套餐");
        e1.setStatus(EntitlementStatusEnum.VERIFIED.getCode());
        ShopPackageEntitlement e2 = new ShopPackageEntitlement();
        e2.setGoodsId(100L);
        e2.setGoodsName("双人招牌套餐");
        e2.setStatus(EntitlementStatusEnum.RESERVED.getCode());
        when(entitlementMapper.selectList(any())).thenReturn(List.of(e1, e2));

        ShopReservation r1 = new ShopReservation();
        r1.setStoreId(1L);
        r1.setStatus(ReservationStatusEnum.VERIFIED.getCode());
        ShopReservation r2 = new ShopReservation();
        r2.setStoreId(1L);
        r2.setStatus(ReservationStatusEnum.NO_SHOW.getCode());
        when(reservationMapper.selectList(any())).thenReturn(List.of(r1, r2));

        ShopStoreSlot hotSlot = new ShopStoreSlot();
        hotSlot.setId(501L);
        hotSlot.setStoreId(1L);
        hotSlot.setSlotDate(LocalDate.now());
        hotSlot.setSlotName("晚市黄金档 19:00");
        hotSlot.setTotalCapacity(20);
        hotSlot.setBookedCount(19);
        hotSlot.setStatus(1);
        when(slotMapper.selectList(any())).thenReturn(List.of(hotSlot));

        when(redisCache.pfCount(any(String[].class))).thenAnswer(inv ->
                inv.getArguments().length == 1 ? 120L : 560L);
        when(redisCache.zCard(anyString())).thenReturn(4L);

        FulfillmentDashboardResVO vo = service.getOverview(7);

        assertEquals(1, vo.getActiveStoreCount());
        assertEquals(2L, vo.getTotalIssuedEntitlements());
        assertEquals(50.0, vo.getOverallVerifyRate());
        assertEquals(50.0, vo.getOverallNoShowRate());
        assertEquals(95.0, vo.getOverallSlotOccupancyRate());

        assertEquals(120L, vo.getStoreMetrics().get(0).getDailyUv());
        assertEquals(560L, vo.getStoreMetrics().get(0).getPeriodUv());

        assertEquals(1, vo.getHotSlotAlerts().size());
        assertEquals(4L, vo.getHotSlotAlerts().get(0).getWaitlistCount());
        assertEquals(1, vo.getTopPackages().size());
        assertEquals(50.0, vo.getTopPackages().get(0).getVerifyRate());
    }
}
