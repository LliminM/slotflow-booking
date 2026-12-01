package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopWaitlistRecord;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.WaitlistStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopWaitlistRecordMapper;
import com.wayn.domain.api.fulfillment.request.WaitlistJoinReqVO;
import com.wayn.domain.api.fulfillment.response.WaitlistResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WaitlistServiceImplTest {

    @Mock
    private ShopWaitlistRecordMapper waitlistMapper;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopStoreMapper storeMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private RedisCache redisCache;
    @Mock
    private RedisLock redisLock;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @Mock
    private IFulfillmentOutboxPublisher outboxPublisher;

    private WaitlistServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopPackageEntitlement.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopWaitlistRecord.class);
    }

    @BeforeEach
    void setUp() {
        service = new WaitlistServiceImpl(
                waitlistMapper, entitlementMapper, storeMapper, slotMapper, reservationMapper,
                new EntitlementStateMachine(), redisCache, redisLock, storeCacheSyncSupport,
                outboxPublisher, null);
    }

    @Test
    void joinWaitlistWritesToZSetAndReturnsLiveRank() {
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(10L);
        ent.setUserId(7L);
        ent.setGoodsName("双人炙烤套餐");
        ent.setStatus(EntitlementStatusEnum.UNUSED.getCode());
        ent.setExpireTime(new Date(System.currentTimeMillis() + 86_400_000L));
        when(entitlementMapper.selectById(10L)).thenReturn(ent);

        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城店");
        when(storeMapper.selectOne(any())).thenReturn(store);

        ShopStoreSlot fullSlot = buildFutureFullSlot();
        when(slotMapper.selectById(100L)).thenReturn(fullSlot);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(waitlistMapper.insert(any(ShopWaitlistRecord.class))).thenAnswer(inv -> {
            ShopWaitlistRecord r = inv.getArgument(0);
            r.setId(301L);
            return 1;
        });
        when(redisCache.zRank(anyString(), eq("301"))).thenReturn(0L);
        when(redisCache.zCard(anyString())).thenReturn(1L);

        WaitlistJoinReqVO req = new WaitlistJoinReqVO();
        req.setEntitlementId(10L);
        req.setStoreId(1L);
        req.setSlotId(100L);

        WaitlistResVO res = service.joinWaitlist(7L, req);

        assertEquals(301L, res.getId());
        assertEquals(1L, res.getRankPosition());
        assertEquals(1L, res.getTotalWaiting());
        verify(redisCache).zAddIfAbsent(anyString(), eq("301"), anyDouble());
    }

    @Test
    void promoteNextSkipsExpiredHeadAndPromotesSecondWaiter() {
        ShopStoreSlot slot = buildFutureFullSlot();
        when(slotMapper.selectById(100L)).thenReturn(slot);
        when(redisCache.luaPopMinWaitlist(anyString())).thenReturn("301", "302");

        // 队首 301 的权益已过期
        ShopWaitlistRecord w1 = new ShopWaitlistRecord();
        w1.setId(301L);
        w1.setEntitlementId(11L);
        w1.setStatus(WaitlistStatusEnum.WAITING.getCode());
        w1.setJoinTimeMillis(1000L);

        ShopPackageEntitlement expiredEnt = new ShopPackageEntitlement();
        expiredEnt.setId(11L);
        expiredEnt.setStatus(EntitlementStatusEnum.WAITLISTED.getCode());
        expiredEnt.setExpireTime(new Date(System.currentTimeMillis() - 10_000L));

        // 第二位 302 有效
        ShopWaitlistRecord w2 = new ShopWaitlistRecord();
        w2.setId(302L);
        w2.setEntitlementId(12L);
        w2.setUserId(88L);
        w2.setStoreId(1L);
        w2.setSlotId(100L);
        w2.setStatus(WaitlistStatusEnum.WAITING.getCode());
        w2.setJoinTimeMillis(2000L);

        ShopPackageEntitlement validEnt = new ShopPackageEntitlement();
        validEnt.setId(12L);
        validEnt.setUserId(88L);
        validEnt.setStatus(EntitlementStatusEnum.WAITLISTED.getCode());
        validEnt.setExpireTime(new Date(System.currentTimeMillis() + 86_400_000L));
        validEnt.setNoShowGraceMinutes(30);

        when(waitlistMapper.selectById(301L)).thenReturn(w1);
        when(waitlistMapper.selectById(302L)).thenReturn(w2);
        when(entitlementMapper.selectById(11L)).thenReturn(expiredEnt);
        when(entitlementMapper.selectById(12L)).thenReturn(validEnt);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(slotMapper.tryBookSlot(100L)).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(reservationMapper.insert(any(ShopReservation.class))).thenAnswer(inv -> {
            ShopReservation r = inv.getArgument(0);
            r.setId(900L);
            return 1;
        });

        Long promotedReservationId = service.promoteNextForSlot(100L);

        assertEquals(900L, promotedReservationId);
        verify(outboxPublisher).saveOutboxMessage(
                eq("RSV_PROMOTED_REMIND:900"), anyString(), eq("900"),
                anyString(), anyString(), anyString(), eq(0));
    }

    @Test
    void promoteNextRequeuesWaiterWithOriginalTimestampWhenSlotRaceLost() {
        ShopStoreSlot slot = buildFutureFullSlot();
        when(slotMapper.selectById(100L)).thenReturn(slot);
        when(redisCache.luaPopMinWaitlist(anyString())).thenReturn("305");

        ShopWaitlistRecord w = new ShopWaitlistRecord();
        w.setId(305L);
        w.setEntitlementId(15L);
        w.setStatus(WaitlistStatusEnum.WAITING.getCode());
        w.setJoinTimeMillis(123456789L);

        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(15L);
        ent.setStatus(EntitlementStatusEnum.WAITLISTED.getCode());
        ent.setExpireTime(new Date(System.currentTimeMillis() + 86_400_000L));

        when(waitlistMapper.selectById(305L)).thenReturn(w);
        when(entitlementMapper.selectById(15L)).thenReturn(ent);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(slotMapper.tryBookSlot(100L)).thenReturn(0);

        assertNull(service.promoteNextForSlot(100L));
        verify(redisCache).zAddIfAbsent(anyString(), eq("305"), eq(123456789.0));
    }

    private ShopStoreSlot buildFutureFullSlot() {
        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setId(100L);
        slot.setStoreId(1L);
        slot.setSlotDate(LocalDate.now().plusDays(1));
        slot.setStartTime(LocalTime.of(19, 0));
        slot.setEndTime(LocalTime.of(20, 30));
        slot.setTotalCapacity(20);
        slot.setBookedCount(20);
        slot.setStatus(1);
        return slot;
    }
}
