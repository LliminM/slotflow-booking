package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopVerificationFlow;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopVerificationFlowMapper;
import com.wayn.domain.api.fulfillment.request.VerifyCodeReqVO;
import com.wayn.domain.api.fulfillment.response.VerifyResultResVO;
import com.wayn.domain.api.trade.entity.Order;
import com.wayn.domain.api.trade.mapper.OrderMapper;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.statemachine.ReservationStateMachine;
import com.wayn.util.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ClerkVerificationServiceImplTest {

    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopVerificationFlowMapper verificationFlowMapper;
    @Mock
    private ShopStoreMapper storeMapper;
    @Mock
    private ShopStoreSlotMapper slotMapper;
    @Mock
    private OrderMapper orderMapper;
    @Mock
    private RedisLock redisLock;
    @Mock
    private RedisCache redisCache;

    private ClerkVerificationServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration config = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopReservation.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), ShopPackageEntitlement.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(config, ""), Order.class);
    }

    @BeforeEach
    void setUp() {
        service = new ClerkVerificationServiceImpl(
                reservationMapper, entitlementMapper, verificationFlowMapper,
                storeMapper, slotMapper, orderMapper,
                new ReservationStateMachine(), new EntitlementStateMachine(),
                redisLock, redisCache, (TransactionTemplate) null);
    }

    @Test
    void verifyByCodeSucceedsCompletesOrderAndRecordsBitMapCheckin() {
        ShopReservation rsv = buildActiveNowReservation();
        ShopPackageEntitlement ent = buildEntitlement(EntitlementStatusEnum.RESERVED.getCode());
        ShopStore store = new ShopStore();
        store.setId(1L);
        store.setName("万象城店");

        when(reservationMapper.selectOne(any())).thenReturn(rsv);
        when(reservationMapper.selectById(500L)).thenReturn(rsv);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(reservationMapper.update(isNull(), any())).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(verificationFlowMapper.insert(any(ShopVerificationFlow.class))).thenAnswer(inv -> {
            ShopVerificationFlow f = inv.getArgument(0);
            f.setId(700L);
            return 1;
        });
        when(entitlementMapper.selectCount(any())).thenReturn(0L);
        when(orderMapper.update(isNull(), any())).thenReturn(1);
        when(storeMapper.selectById(1L)).thenReturn(store);

        VerifyCodeReqVO req = new VerifyCodeReqVO();
        req.setVerifyCode("SF1234567890");

        VerifyResultResVO res = service.verifyByCode(2001L, 1L, req);

        assertEquals(700L, res.getFlowId());
        assertEquals("VERIFY:500", res.getVerifyFlowKey());
        assertTrue(res.getOrderCompleted());
        verify(redisCache).setBit(anyString(), anyLong(), eq(true));
        verify(redisLock).unLock(anyString());
    }

    @Test
    void verifyByCodeRejectsCrossStoreClerk() {
        ShopReservation rsv = buildActiveNowReservation();
        when(reservationMapper.selectOne(any())).thenReturn(rsv);

        VerifyCodeReqVO req = new VerifyCodeReqVO();
        req.setVerifyCode("SF1234567890");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.verifyByCode(2002L, 2L, req));

        assertEquals("非本门店预约，禁止跨店核销", ex.getMsg());
        verify(verificationFlowMapper, never()).insert(any(ShopVerificationFlow.class));
    }

    @Test
    void verifyByCodeRejectsRefundingEntitlementToPreventFundLoss() {
        ShopReservation rsv = buildActiveNowReservation();
        ShopPackageEntitlement refundingEnt = buildEntitlement(EntitlementStatusEnum.REFUNDING.getCode());
        when(reservationMapper.selectOne(any())).thenReturn(rsv);
        when(reservationMapper.selectById(500L)).thenReturn(rsv);
        when(entitlementMapper.selectById(10L)).thenReturn(refundingEnt);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);

        VerifyCodeReqVO req = new VerifyCodeReqVO();
        req.setVerifyCode("SF1234567890");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.verifyByCode(2001L, 1L, req));

        assertTrue(ex.getMsg().contains("已申请退款"));
        verify(redisCache, never()).setBit(anyString(), anyLong(), anyBoolean());
    }

    @Test
    void verifyByCodeRejectsDuplicateFlowKey() {
        ShopReservation rsv = buildActiveNowReservation();
        ShopPackageEntitlement ent = buildEntitlement(EntitlementStatusEnum.RESERVED.getCode());
        when(reservationMapper.selectOne(any())).thenReturn(rsv);
        when(reservationMapper.selectById(500L)).thenReturn(rsv);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(reservationMapper.update(isNull(), any())).thenReturn(1);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);
        when(verificationFlowMapper.insert(any(ShopVerificationFlow.class)))
                .thenThrow(new DuplicateKeyException("uk_verify_flow_key"));

        VerifyCodeReqVO req = new VerifyCodeReqVO();
        req.setVerifyCode("SF1234567890");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.verifyByCode(2001L, 1L, req));

        assertTrue(ex.getMsg().contains("请勿重复扫码"));
    }

    @Test
    void verifyByCodeRejectsOutsideValidTimeWindow() {
        ShopReservation tomorrowRsv = buildActiveNowReservation();
        tomorrowRsv.setSlotDate(LocalDate.now().plusDays(1));
        ShopPackageEntitlement ent = buildEntitlement(EntitlementStatusEnum.RESERVED.getCode());
        when(reservationMapper.selectOne(any())).thenReturn(tomorrowRsv);
        when(entitlementMapper.selectById(10L)).thenReturn(ent);

        VerifyCodeReqVO req = new VerifyCodeReqVO();
        req.setVerifyCode("SF1234567890");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.verifyByCode(2001L, 1L, req));

        assertTrue(ex.getMsg().contains("未到可核销时间"));
    }

    private ShopReservation buildActiveNowReservation() {
        ShopReservation rsv = new ShopReservation();
        rsv.setId(500L);
        rsv.setReservationNo("RSV500");
        rsv.setEntitlementId(10L);
        rsv.setUserId(7L);
        rsv.setStoreId(1L);
        rsv.setSlotId(100L);
        rsv.setSlotDate(LocalDate.now());
        LocalTime now = LocalTime.now();
        rsv.setSlotStartTime(now.isAfter(LocalTime.of(0, 10)) ? now.minusMinutes(5) : LocalTime.MIN);
        rsv.setSlotEndTime(now.isBefore(LocalTime.of(23, 0)) ? now.plusMinutes(55) : LocalTime.MAX);
        rsv.setVerifyCode("SF1234567890");
        rsv.setStatus(ReservationStatusEnum.RESERVED.getCode());
        return rsv;
    }

    private ShopPackageEntitlement buildEntitlement(String status) {
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(10L);
        ent.setOrderId(999L);
        ent.setUserId(7L);
        ent.setGoodsName("双人炙烤套餐");
        ent.setStatus(status);
        ent.setNoShowGraceMinutes(30);
        return ent;
    }
}
