package com.wayn.domain.fulfillment.service.impl;

import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlotTemplate;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotTemplateMapper;
import com.wayn.domain.api.fulfillment.request.SlotAdjustReqVO;
import com.wayn.domain.api.fulfillment.request.SlotReleaseReqVO;
import com.wayn.domain.api.fulfillment.response.SlotReleaseResVO;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.util.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StoreSlotAdminServiceImplTest {

    @Mock
    private ShopStoreMapper shopStoreMapper;
    @Mock
    private ShopStoreSlotTemplateMapper templateMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @InjectMocks
    private StoreSlotAdminServiceImpl service;

    @Test
    void releaseSlotsRespectsDayTypeAndSkipsExisting() {
        ShopStore store = new ShopStore();
        store.setId(1L);
        when(shopStoreMapper.selectOne(any())).thenReturn(store);

        // 2026-12-04 是周五（工作日），2026-12-05 是周六（周末）
        ShopStoreSlotTemplate weekdayTpl = new ShopStoreSlotTemplate();
        weekdayTpl.setStoreId(1L);
        weekdayTpl.setSlotCode("DINNER_WD");
        weekdayTpl.setSlotName("工作日晚市");
        weekdayTpl.setStartTime(LocalTime.of(19, 0));
        weekdayTpl.setEndTime(LocalTime.of(20, 30));
        weekdayTpl.setDayType(1);
        weekdayTpl.setDefaultCapacity(15);

        ShopStoreSlotTemplate weekendTpl = new ShopStoreSlotTemplate();
        weekendTpl.setStoreId(1L);
        weekendTpl.setSlotCode("DINNER_WE");
        weekendTpl.setSlotName("周末晚市");
        weekendTpl.setStartTime(LocalTime.of(19, 0));
        weekendTpl.setEndTime(LocalTime.of(20, 30));
        weekendTpl.setDayType(2);
        weekendTpl.setDefaultCapacity(25);

        when(templateMapper.selectList(any())).thenReturn(List.of(weekdayTpl, weekendTpl));
        // 周五不存在（新建），周六已存在（幂等跳过）
        ShopStoreSlot existingSaturday = new ShopStoreSlot();
        existingSaturday.setId(100L);
        existingSaturday.setTotalCapacity(25);
        existingSaturday.setBookedCount(5);
        existingSaturday.setStatus(1);
        when(slotMapper.selectOne(any())).thenReturn(null, existingSaturday);

        SlotReleaseReqVO reqVO = new SlotReleaseReqVO();
        reqVO.setStoreId(1L);
        reqVO.setStartDate(LocalDate.of(2026, 12, 4));
        reqVO.setEndDate(LocalDate.of(2026, 12, 5));

        SlotReleaseResVO res = service.releaseSlots(reqVO);

        assertEquals(1, res.getCreatedCount());
        assertEquals(1, res.getSkippedCount());
        verify(slotMapper).insert(any(ShopStoreSlot.class));
        verify(storeCacheSyncSupport).evictStoreDateSlotsStaticCache(1L, LocalDate.of(2026, 12, 4));
    }

    @Test
    void adjustSlotRejectsCapacityLowerThanBookedCount() {
        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setId(10L);
        slot.setTotalCapacity(20);
        slot.setBookedCount(12);
        when(slotMapper.selectById(10L)).thenReturn(slot);

        SlotAdjustReqVO reqVO = new SlotAdjustReqVO();
        reqVO.setTotalCapacity(10);

        assertThrows(BusinessException.class, () -> service.adjustSlot(10L, reqVO));
    }

    @Test
    void adjustSlotUpdatesCapacityAndRefreshesRedisCounter() {
        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setId(10L);
        slot.setStoreId(1L);
        slot.setSlotDate(LocalDate.of(2026, 12, 5));
        slot.setTotalCapacity(20);
        slot.setBookedCount(12);
        slot.setStatus(1);
        when(slotMapper.selectById(10L)).thenReturn(slot);

        SlotAdjustReqVO reqVO = new SlotAdjustReqVO();
        reqVO.setTotalCapacity(25);
        reqVO.setStatus(1);

        ShopStoreSlot updated = service.adjustSlot(10L, reqVO);

        assertEquals(25, updated.getTotalCapacity());
        verify(slotMapper).updateById(slot);
        verify(storeCacheSyncSupport).syncSlotRemainCounter(slot);
        verify(storeCacheSyncSupport).evictStoreDateSlotsStaticCache(1L, LocalDate.of(2026, 12, 5));
    }
}
