package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.request.ReservationCreateReqVO;
import com.wayn.domain.api.fulfillment.response.ReservationResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.support.SlotReservationRateLimiter;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReservationServiceImplTest {

    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopStoreMapper storeMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private SlotReservationRateLimiter rateLimiter;
    @Mock
    private RedisCache redisCache;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @Mock
    private IFulfillmentOutboxPublisher outboxPublisher;

    private ReservationServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ShopPackageEntitlement.class);
    }

    @BeforeEach
    void setUp() {
        service = new ReservationServiceImpl(
                entitlementMapper, storeMapper, slotMapper, reservationMapper,
                new EntitlementStateMachine(), rateLimiter, redisCache,
                storeCacheSyncSupport, outboxPublisher, null);
    }

    @Test
    void v2RedisLuaReservesAtomicallyAndWritesOutboxMessages() {
        mockValidPrerequisites();
        when(rateLimiter.allowReserve(100L, 7L)).thenReturn(true);
        when(redisCache.luaReserveSlot(anyString(), anyString(), anyString(), anyInt())).thenReturn(1L);
        when(slotMapper.tryBookSlot(100L)).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(reservationMapper.insert(any(ShopReservation.class))).thenAnswer(inv -> {
            ShopReservation r = inv.getArgument(0);
            r.setId(500L);
            return 1;
        });

        ReservationCreateReqVO reqVO = buildReq(ReservationServiceImpl.MODE_V2_REDIS_LUA);
        ReservationResVO res = service.createReservation(7L, reqVO);

        assertEquals(500L, res.getId());
        assertEquals(ReservationServiceImpl.MODE_V2_REDIS_LUA, res.getModeUsed());
        assertNotNull(res.getVerifyCode());
        verify(redisCache).deleteObject(anyString());
        verify(outboxPublisher, atLeastOnce()).saveOutboxMessage(
                anyString(), anyString(), eq("500"), anyString(), anyString(), anyString(), any());
    }

    @Test
    void v2RedisLuaFastFailsWithoutHittingDatabaseWhenSlotFull() {
        mockValidPrerequisites();
        when(rateLimiter.allowReserve(100L, 7L)).thenReturn(true);
        when(redisCache.luaReserveSlot(anyString(), anyString(), anyString(), anyInt())).thenReturn(-1L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.createReservation(7L, buildReq(ReservationServiceImpl.MODE_V2_REDIS_LUA)));

        assertEquals("该时段已约满，可点击加入候补排队", ex.getMsg());
        verify(slotMapper, never()).tryBookSlot(any());
    }

    @Test
    void v2RedisLuaRollsBackPreDeductedSlotWhenDbTransactionFails() {
        mockValidPrerequisites();
        when(rateLimiter.allowReserve(100L, 7L)).thenReturn(true);
        when(redisCache.luaReserveSlot(anyString(), anyString(), anyString(), anyInt())).thenReturn(1L);
        when(slotMapper.tryBookSlot(100L)).thenReturn(0);

        assertThrows(BusinessException.class,
                () -> service.createReservation(7L, buildReq(ReservationServiceImpl.MODE_V2_REDIS_LUA)));

        verify(redisCache).luaReleaseSlot(anyString(), anyString(), anyString());
    }

    @Test
    void v2SmoothlyFallsBackToMysqlCasWhenSnapshotNotWarmed() {
        mockValidPrerequisites();
        when(rateLimiter.allowReserve(100L, 7L)).thenReturn(true);
        when(redisCache.luaReserveSlot(anyString(), anyString(), anyString(), anyInt())).thenReturn(-2L);
        when(slotMapper.tryBookSlot(100L)).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(reservationMapper.insert(any(ShopReservation.class))).thenReturn(1);

        ReservationResVO res = service.createReservation(7L, buildReq(ReservationServiceImpl.MODE_V2_REDIS_LUA));

        assertEquals(ReservationServiceImpl.MODE_V2_FALLBACK_MYSQL, res.getModeUsed());
        verify(redisCache, never()).luaReleaseSlot(anyString(), anyString(), anyString());
    }

    @Test
    void v1MysqlCasBypassesRedisLuaAndUsesDatabaseConditionUpdate() {
        mockValidPrerequisites();
        when(slotMapper.tryBookSlot(100L)).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(reservationMapper.insert(any(ShopReservation.class))).thenReturn(1);

        ReservationResVO res = service.createReservation(7L, buildReq(ReservationServiceImpl.MODE_V1_MYSQL_CAS));

        assertEquals(ReservationServiceImpl.MODE_V1_MYSQL_CAS, res.getModeUsed());
        verify(rateLimiter, never()).allowReserve(any(), any());
        verify(redisCache, never()).luaReserveSlot(anyString(), anyString(), anyString(), anyInt());
    }

    private void mockValidPrerequisites() {
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(10L);
        ent.setUserId(7L);
        ent.setGoodsName("双人炙烤套餐");
        ent.setStatus(EntitlementStatusEnum.UNUSED.getCode());
        ent.setExpireTime(new Date(System.currentTimeMillis() + 86_400_000L));
        ent.setApplicableStoreIds("1,2");
        ent.setNoShowGraceMinutes(30);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);

        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城店");
        store.setAddress("万象城L4");
        store.setStatus(1);
        store.setDelFlag(false);
        when(storeMapper.selectOne(any())).thenReturn(store);

        ShopStoreSlot slot = new ShopStoreSlot();
        slot.setId(100L);
        slot.setStoreId(1L);
        slot.setSlotDate(LocalDate.now().plusDays(1));
        slot.setStartTime(LocalTime.of(19, 0));
        slot.setEndTime(LocalTime.of(20, 30));
        slot.setTotalCapacity(20);
        slot.setBookedCount(5);
        slot.setStatus(1);
        when(slotMapper.selectById(100L)).thenReturn(slot);
    }

    private ReservationCreateReqVO buildReq(String mode) {
        ReservationCreateReqVO req = new ReservationCreateReqVO();
        req.setEntitlementId(10L);
        req.setStoreId(1L);
        req.setSlotId(100L);
        req.setMode(mode);
        return req;
    }
}
