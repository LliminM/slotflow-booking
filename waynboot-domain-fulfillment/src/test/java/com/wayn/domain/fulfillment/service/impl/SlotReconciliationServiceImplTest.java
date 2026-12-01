package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopSlotReconcileLog;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopSlotReconcileLogMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.response.SlotReconcileSummaryResVO;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SlotReconciliationServiceImplTest {

    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private ShopSlotReconcileLogMapper reconcileLogMapper;
    @Mock
    private RedisCache redisCache;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @InjectMocks
    private SlotReconciliationServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ShopStoreSlot.class);
    }

    @Test
    void reconcileDbBookedCountsDetectsMismatchRepairsAndSyncsRedis() {
        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setId(100L);
        slot.setStoreId(1L);
        slot.setSlotDate(LocalDate.now());
        slot.setTotalCapacity(20);
        slot.setBookedCount(5); // DB 记为 5，但实际有效预约只有 2 条
        slot.setStatus(1);
        when(slotMapper.selectList(any())).thenReturn(List.of(slot));

        ShopReservation r1 = new ShopReservation();
        r1.setSlotId(100L);
        r1.setStatus(ReservationStatusEnum.RESERVED.getCode());
        ShopReservation r2 = new ShopReservation();
        r2.setSlotId(100L);
        r2.setStatus(ReservationStatusEnum.VERIFIED.getCode());
        when(reservationMapper.selectList(any())).thenReturn(List.of(r1, r2));
        when(slotMapper.update(isNull(), any())).thenReturn(1);

        SlotReconcileSummaryResVO summary = service.reconcileDbBookedCounts(7, true);

        assertEquals(1, summary.getCheckedSlotCount());
        assertEquals(1, summary.getMismatchCount());
        assertEquals(1, summary.getRepairedCount());
        assertEquals(2, slot.getBookedCount());
        verify(storeCacheSyncSupport).syncSlotRemainCounter(slot);
        verify(reconcileLogMapper).insert(any(ShopSlotReconcileLog.class));
    }

    @Test
    void calibrateRedisSlotRemainsDetectsDriftAndRefreshesCounter() {
        ShopStoreSlot slot1 = new ShopStoreSlot();
        slot1.setId(101L);
        slot1.setStoreId(1L);
        slot1.setSlotDate(LocalDate.now());
        slot1.setTotalCapacity(20);
        slot1.setBookedCount(10); // 期望 remain = 10
        slot1.setStatus(1);

        ShopStoreSlot slot2 = new ShopStoreSlot();
        slot2.setId(102L);
        slot2.setStoreId(1L);
        slot2.setSlotDate(LocalDate.now());
        slot2.setTotalCapacity(20);
        slot2.setBookedCount(15); // 期望 remain = 5
        slot2.setStatus(1);

        when(slotMapper.selectList(any())).thenReturn(List.of(slot1, slot2));
        // Pipeline 返回：slot1 正常(10)，slot2 漂移(8 != 5)
        when(redisCache.pipelineGetObjects(anyList())).thenReturn(List.of(10, 8));

        SlotReconcileSummaryResVO summary = service.calibrateRedisSlotRemains(7, true);

        assertEquals(2, summary.getCheckedSlotCount());
        assertEquals(1, summary.getMismatchCount());
        assertEquals(1, summary.getRepairedCount());
        verify(storeCacheSyncSupport).syncSlotRemainCounter(slot2);
        verify(reconcileLogMapper).insert(any(ShopSlotReconcileLog.class));
    }
}
