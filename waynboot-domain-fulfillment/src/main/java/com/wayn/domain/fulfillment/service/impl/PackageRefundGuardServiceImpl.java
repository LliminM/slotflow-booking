package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.service.IPackageRefundGuardService;
import com.wayn.domain.api.fulfillment.service.IReservationLifecycleService;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.domain.api.goods.entity.Goods;
import com.wayn.domain.api.goods.service.IGoodsService;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 跨领域防资损与核销评价守卫实现。
 *
 * <p>核心防资损链路：
 * <ol>
 *   <li>顾客发起退款时，按 {@code entitlementId} 升序依次加分布式锁（防多锁死锁），与店员扫码核销互斥；</li>
 *   <li>若订单下任一套餐券已到店核销（{@code VERIFIED}），立即拒绝退款；</li>
 *   <li>若套餐券正在预约（{@code RESERVED}）或候补（{@code WAITLISTED}），在事务内自动联动取消预约/释放门店名额或移出候补队列；</li>
 *   <li>CAS 锁定所有未核销权益为 {@code REFUNDING}，使后续任何核销扫码必然失败；</li>
 *   <li>管理端退款确认成功后 CAS 转为终态 {@code REFUNDED}。</li>
 * </ol>
 */
@Slf4j
@Service
public class PackageRefundGuardServiceImpl implements IPackageRefundGuardService {

    private static final int FULFILLMENT_TYPE_PACKAGE = 1;

    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopReservationMapper reservationMapper;
    private final IReservationLifecycleService reservationLifecycleService;
    private final IWaitlistService waitlistService;
    private final IGoodsService goodsService;
    private final EntitlementStateMachine entitlementStateMachine;
    private final RedisLock redisLock;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public PackageRefundGuardServiceImpl(ShopPackageEntitlementMapper entitlementMapper,
                                         ShopReservationMapper reservationMapper,
                                         IReservationLifecycleService reservationLifecycleService,
                                         IWaitlistService waitlistService,
                                         IGoodsService goodsService,
                                         EntitlementStateMachine entitlementStateMachine,
                                         RedisLock redisLock,
                                         PlatformTransactionManager transactionManager) {
        this(entitlementMapper, reservationMapper, reservationLifecycleService, waitlistService,
                goodsService, entitlementStateMachine, redisLock,
                transactionManager == null ? null : new TransactionTemplate(transactionManager));
    }

    PackageRefundGuardServiceImpl(ShopPackageEntitlementMapper entitlementMapper,
                                  ShopReservationMapper reservationMapper,
                                  IReservationLifecycleService reservationLifecycleService,
                                  IWaitlistService waitlistService,
                                  IGoodsService goodsService,
                                  EntitlementStateMachine entitlementStateMachine,
                                  RedisLock redisLock,
                                  TransactionTemplate transactionTemplate) {
        this.entitlementMapper = entitlementMapper;
        this.reservationMapper = reservationMapper;
        this.reservationLifecycleService = reservationLifecycleService;
        this.waitlistService = waitlistService;
        this.goodsService = goodsService;
        this.entitlementStateMachine = entitlementStateMachine;
        this.redisLock = redisLock;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void lockAndPrepareRefundForOrder(Long orderId) {
        if (orderId == null) {
            return;
        }
        List<ShopPackageEntitlement> entitlements = entitlementMapper.selectList(
                Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                        .eq(ShopPackageEntitlement::getOrderId, orderId));
        if (CollectionUtils.isEmpty(entitlements)) {
            // 非到店套餐订单，直接放行原有商城退款逻辑
            return;
        }

        // 按 entitlementId 升序加多把分布式锁，彻底避免交叉死锁
        List<Long> sortedIds = entitlements.stream()
                .map(ShopPackageEntitlement::getId)
                .filter(Objects::nonNull)
                .distinct()
                .sorted(Comparator.naturalOrder())
                .toList();

        List<String> lockedKeys = new ArrayList<>(sortedIds.size());
        try {
            for (Long entId : sortedIds) {
                String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(entId);
                if (!redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS)) {
                    throw new BusinessException(ReturnCodeEnum.ERROR, "套餐权益正在核销或预约处理中，请稍后再试退款");
                }
                lockedKeys.add(lockKey);
            }
            executeInTransaction(() -> {
                prepareRefundInsideLocks(orderId);
                return null;
            });
        } finally {
            for (int i = lockedKeys.size() - 1; i >= 0; i--) {
                redisLock.unLock(lockedKeys.get(i));
            }
        }
    }

    @Override
    public void completeRefundForOrder(Long orderId) {
        if (orderId == null) {
            return;
        }
        List<ShopPackageEntitlement> refundingList = entitlementMapper.selectList(
                Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                        .eq(ShopPackageEntitlement::getOrderId, orderId)
                        .eq(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.REFUNDING.getCode()));
        if (CollectionUtils.isEmpty(refundingList)) {
            return;
        }
        Date now = new Date();
        for (ShopPackageEntitlement ent : refundingList) {
            LambdaUpdateWrapper<ShopPackageEntitlement> wrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, ent.getId())
                    .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.REFUNDED.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(wrapper, EntitlementStatusEnum.REFUNDING);
            entitlementMapper.update(null, wrapper);
        }
        log.info("退款确认完成，套餐权益已流转至 REFUNDED, orderId={}, count={}", orderId, refundingList.size());
    }

    @Override
    public void rejectRefundForOrder(Long orderId) {
        if (orderId == null) {
            return;
        }
        List<ShopPackageEntitlement> refundingList = entitlementMapper.selectList(
                Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                        .eq(ShopPackageEntitlement::getOrderId, orderId)
                        .eq(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.REFUNDING.getCode()));
        if (CollectionUtils.isEmpty(refundingList)) {
            return;
        }
        Date now = new Date();
        for (ShopPackageEntitlement ent : refundingList) {
            EntitlementStatusEnum target = (ent.getExpireTime() != null && ent.getExpireTime().before(now))
                    ? EntitlementStatusEnum.EXPIRED
                    : EntitlementStatusEnum.UNUSED;
            LambdaUpdateWrapper<ShopPackageEntitlement> wrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, ent.getId())
                    .set(ShopPackageEntitlement::getStatus, target.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(wrapper, EntitlementStatusEnum.REFUNDING);
            entitlementMapper.update(null, wrapper);
        }
    }

    @Override
    public void ensurePackageVerifiedForComment(Long userId, Long orderGoodsId, Long goodsId) {
        if (goodsId == null) {
            return;
        }
        Goods goods = goodsService.getById(goodsId);
        if (goods == null || !Objects.equals(goods.getFulfillmentType(), FULFILLMENT_TYPE_PACKAGE)) {
            return;
        }
        Long verifiedCount = entitlementMapper.selectCount(Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                .eq(ShopPackageEntitlement::getUserId, userId)
                .eq(orderGoodsId != null, ShopPackageEntitlement::getOrderGoodsId, orderGoodsId)
                .eq(orderGoodsId == null, ShopPackageEntitlement::getGoodsId, goodsId)
                .eq(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.VERIFIED.getCode()));
        if (verifiedCount == null || verifiedCount <= 0) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "到店套餐需在门店完成扫码核销消费后方可发表评价");
        }
    }

    private void prepareRefundInsideLocks(Long orderId) {
        List<ShopPackageEntitlement> freshList = entitlementMapper.selectList(
                Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                        .eq(ShopPackageEntitlement::getOrderId, orderId));
        Date now = new Date();
        for (ShopPackageEntitlement ent : freshList) {
            EntitlementStatusEnum current = EntitlementStatusEnum.fromCode(ent.getStatus());
            if (current == EntitlementStatusEnum.VERIFIED) {
                throw new BusinessException(ReturnCodeEnum.ORDER_CANNOT_REFUND_ERROR,
                        "该订单包含已到店核销的套餐券，禁止申请退款");
            }
            if (current == EntitlementStatusEnum.REFUNDING || current == EntitlementStatusEnum.REFUNDED) {
                continue;
            }
            if (current == EntitlementStatusEnum.WAITLISTED) {
                waitlistService.cancelWaitlistForRefund(ent.getId());
            } else if (current == EntitlementStatusEnum.RESERVED) {
                ShopReservation activeRsv = reservationMapper.selectOne(Wrappers.lambdaQuery(ShopReservation.class)
                        .eq(ShopReservation::getEntitlementId, ent.getId())
                        .eq(ShopReservation::getStatus, ReservationStatusEnum.RESERVED.getCode())
                        .last("limit 1"));
                if (activeRsv != null) {
                    reservationLifecycleService.cancelReservationForRefund(activeRsv.getId(), "订单申请退款自动取消预约并释放名额");
                }
            }
            entitlementStateMachine.validateTransition(ent.getStatus(), EntitlementStatusEnum.REFUNDING,
                    "当前套餐券状态不允许退款（当前状态：" + ent.getStatus() + "）");
            LambdaUpdateWrapper<ShopPackageEntitlement> wrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, ent.getId())
                    .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.REFUNDING.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(wrapper, current);
            if (entitlementMapper.update(null, wrapper) != 1) {
                throw new BusinessException(ReturnCodeEnum.ORDER_CANNOT_REFUND_ERROR,
                        "退款锁定套餐权益失败（并发状态变化），请重试");
            }
        }
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }
}
