package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.statemachine.ReservationStateMachine;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.util.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReservationLifecycleServiceImplTest {

    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private RedisLock redisLock;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @Mock
    private IFulfillmentOutboxPublisher outboxPublisher;

    private ReservationLifecycleServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopReservation.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopPackageEntitlement.class);
    }

    @BeforeEach
    void setUp() {
        service = new ReservationLifecycleServiceImpl(
                reservationMapper, entitlementMapper, slotMapper,
                new ReservationStateMachine(), new EntitlementStateMachine(),
                redisLock, storeCacheSyncSupport, outboxPublisher, null);
    }

    @Test
    void cancelReservationReleasesSlotRestoresEntitlementAndTriggersWaitlistPromote() {
        ShopReservation rsv = buildFutureReservation(ReservationStatusEnum.RESERVED.getCode());
        ShopPackageEntitlement ent = buildEntitlement(EntitlementStatusEnum.RESERVED.getCode(), 120);
        when(reservationMapper.selectById(50L)).thenReturn(rsv);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(reservationMapper.update(isNull(), any())).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        ShopStoreSlot latestSlot = new ShopStoreSlot();
        latestSlot.setId(100L);
        when(slotMapper.selectById(100L)).thenReturn(latestSlot);

        service.cancelReservationByUser(7L, 50L, "行程有变");

        verify(slotMapper).tryReleaseSlot(100L);
        verify(outboxPublisher).saveOutboxMessage(
                anyString(), eq(LocalMessageTopics.RESERVATION_WAITLIST_PROMOTE), eq("100"),
                anyString(), anyString(), anyString(), eq(0));
        verify(storeCacheSyncSupport).syncSlotRemainCounter(latestSlot);
        verify(redisLock).unLock(anyString());
    }

    @Test
    void duplicateCancelIsIdempotentAndDoesNotReleaseSlotTwice() {
        ShopReservation alreadyCanceled = buildFutureReservation(ReservationStatusEnum.CANCELED.getCode());
        when(reservationMapper.selectById(50L)).thenReturn(alreadyCanceled);

        service.cancelReservationByUser(7L, 50L, "重复点击");

        verify(slotMapper, never()).tryReleaseSlot(any());
        verify(outboxPublisher, never()).saveOutboxMessage(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void cancelPastDeadlineIsRejected() {
        ShopReservation soonRsv = new ShopReservation();
        soonRsv.setId(51L);
        soonRsv.setUserId(7L);
        soonRsv.setEntitlementId(10L);
        soonRsv.setSlotDate(LocalDate.now());
        soonRsv.setSlotStartTime(LocalTime.now().plusMinutes(10));
        soonRsv.setStatus(ReservationStatusEnum.RESERVED.getCode());

        ShopPackageEntitlement ent = buildEntitlement(EntitlementStatusEnum.RESERVED.getCode(), 120);
        when(reservationMapper.selectById(51L)).thenReturn(soonRsv);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);

        assertThrows(BusinessException.class, () -> service.cancelReservationByUser(7L, 51L, "临时取消"));
        verify(slotMapper, never()).tryReleaseSlot(any());
    }

    @Test
    void handleNoShowTimeoutTransitionsReservedAndSkipsVerifiedIdempotently() {
        ShopReservation verified = buildFutureReservation(ReservationStatusEnum.VERIFIED.getCode());
        when(reservationMapper.selectById(60L)).thenReturn(verified);
        assertFalse(service.handleNoShowTimeout(60L));

        ShopReservation reserved = buildFutureReservation(ReservationStatusEnum.RESERVED.getCode());
        reserved.setId(61L);
        ShopPackageEntitlement ent = buildEntitlement(EntitlementStatusEnum.RESERVED.getCode(), 120);
        when(reservationMapper.selectById(61L)).thenReturn(reserved);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(reservationMapper.update(isNull(), any())).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);

        assertTrue(service.handleNoShowTimeout(61L));
        verify(outboxPublisher).saveOutboxMessage(
                eq("RSV_NO_SHOW_NOTIFY:61"), eq(LocalMessageTopics.RESERVATION_REMIND), eq("61"),
                anyString(), anyString(), anyString(), eq(0));
    }

    private ShopReservation buildFutureReservation(String status) {
        ShopReservation rsv = new ShopReservation();
        rsv.setId(50L);
        rsv.setReservationNo("RSV50");
        rsv.setUserId(7L);
        rsv.setEntitlementId(10L);
        rsv.setStoreId(1L);
        rsv.setSlotId(100L);
        rsv.setSlotDate(LocalDate.now().plusDays(2));
        rsv.setSlotStartTime(LocalTime.of(19, 0));
        rsv.setSlotEndTime(LocalTime.of(20, 30));
        rsv.setStatus(status);
        return rsv;
    }

    private ShopPackageEntitlement buildEntitlement(String status, int cancelDeadlineMinutes) {
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(10L);
        ent.setUserId(7L);
        ent.setStatus(status);
        ent.setCancelDeadlineMinutes(cancelDeadlineMinutes);
        ent.setExpireTime(new Date(System.currentTimeMillis() + 86_400_000L));
        return ent;
    }
}
