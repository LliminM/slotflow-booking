package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.service.IReservationLifecycleService;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.util.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PackageRefundGuardServiceImplTest {

    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private IReservationLifecycleService reservationLifecycleService;
    @Mock
    private IWaitlistService waitlistService;
    @Mock
    private IGoodsService goodsService;
    @Mock
    private RedisLock redisLock;

    private PackageRefundGuardServiceImpl service;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ShopPackageEntitlement.class);
    }

    @BeforeEach
    void setUp() {
        service = new PackageRefundGuardServiceImpl(
                entitlementMapper, reservationMapper, reservationLifecycleService,
                waitlistService, goodsService, new EntitlementStateMachine(), redisLock, (TransactionTemplate) null);
    }

    @Test
    void lockAndPrepareRefundRejectsAlreadyVerifiedOrder() {
        ShopPackageEntitlement verified = new ShopPackageEntitlement();
        verified.setId(20L);
        verified.setOrderId(101L);
        verified.setStatus(EntitlementStatusEnum.VERIFIED.getCode());

        when(entitlementMapper.selectList(any())).thenReturn(List.of(verified), List.of(verified));
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.lockAndPrepareRefundForOrder(101L));

        assertTrue(ex.getMsg().contains("已到店核销"));
        verify(redisLock).unLock(RedisKeyEnum.ENTITLEMENT_LOCK.getKey(20L));
    }

    @Test
    void lockAndPrepareRefundLocksInSortedOrderCancelsReservationAndWaitlistAndLocksRefunding() {
        ShopPackageEntitlement e2 = new ShopPackageEntitlement();
        e2.setId(20L);
        e2.setOrderId(102L);
        e2.setStatus(EntitlementStatusEnum.WAITLISTED.getCode());

        ShopPackageEntitlement e1 = new ShopPackageEntitlement();
        e1.setId(10L);
        e1.setOrderId(102L);
        e1.setStatus(EntitlementStatusEnum.RESERVED.getCode());

        ShopReservation activeRsv = new ShopReservation();
        activeRsv.setId(501L);
        activeRsv.setEntitlementId(10L);
        activeRsv.setStatus(ReservationStatusEnum.RESERVED.getCode());

        when(entitlementMapper.selectList(any())).thenReturn(List.of(e2, e1), List.of(e2, e1));
        when(redisLock.tryLock(anyString(), anyLong(), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(true);
        when(reservationMapper.selectOne(any())).thenReturn(activeRsv);
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);

        service.lockAndPrepareRefundForOrder(102L);

        // 验证严格按 ID 升序加锁、逆序解锁，防止多锁死锁
        InOrder inOrder = inOrder(redisLock);
        inOrder.verify(redisLock).tryLock(RedisKeyEnum.ENTITLEMENT_LOCK.getKey(10L), 2000, 0, TimeUnit.MILLISECONDS);
        inOrder.verify(redisLock).tryLock(RedisKeyEnum.ENTITLEMENT_LOCK.getKey(20L), 2000, 0, TimeUnit.MILLISECONDS);
        inOrder.verify(redisLock).unLock(RedisKeyEnum.ENTITLEMENT_LOCK.getKey(20L));
        inOrder.verify(redisLock).unLock(RedisKeyEnum.ENTITLEMENT_LOCK.getKey(10L));

        verify(waitlistService).cancelWaitlistForRefund(20L);
        verify(reservationLifecycleService).cancelReservationForRefund(eq(501L), anyString());
    }

    @Test
    void ensurePackageVerifiedForCommentBlocksUnverifiedAndAllowsVerified() {
        Goods pkg = new Goods();
        pkg.setId(1001L);
        pkg.setFulfillmentType(1);
        when(goodsService.getById(1001L)).thenReturn(pkg);
        when(entitlementMapper.selectCount(any())).thenReturn(0L, 1L);

        assertThrows(BusinessException.class,
                () -> service.ensurePackageVerifiedForComment(7L, 501L, 1001L));
        assertDoesNotThrow(() -> service.ensurePackageVerifiedForComment(7L, 501L, 1001L));
    }
}
