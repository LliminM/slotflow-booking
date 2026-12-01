package com.wayn.domain.fulfillment.service.impl;

import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.data.redis.constant.RedisKeyEnum;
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
import com.wayn.domain.api.fulfillment.service.IReservationLifecycleService;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.statemachine.ReservationStateMachine;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.message.core.constant.MQConstants;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 预约生命周期服务实现：自主取消释位、退款联动取消与爽约超时流转。
 * 严格遵循“分布式锁在事务外 + 事务内双状态机 CAS + Outbox 本地消息同事务落库”，
 * 保证重复取消幂等且绝不重复释放名额。
 */
@Slf4j
@Service
public class ReservationLifecycleServiceImpl implements IReservationLifecycleService {

    private final ShopReservationMapper reservationMapper;
    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final ReservationStateMachine reservationStateMachine;
    private final EntitlementStateMachine entitlementStateMachine;
    private final RedisLock redisLock;
    private final StoreCacheSyncSupport storeCacheSyncSupport;
    private final IFulfillmentOutboxPublisher outboxPublisher;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public ReservationLifecycleServiceImpl(ShopReservationMapper reservationMapper,
                                           ShopPackageEntitlementMapper entitlementMapper,
                                           ShopStoreSlotMapper slotMapper,
                                           ReservationStateMachine reservationStateMachine,
                                           EntitlementStateMachine entitlementStateMachine,
                                           RedisLock redisLock,
                                           StoreCacheSyncSupport storeCacheSyncSupport,
                                           ObjectProvider<IFulfillmentOutboxPublisher> outboxPublisherProvider,
                                           PlatformTransactionManager transactionManager) {
        this(reservationMapper, entitlementMapper, slotMapper, reservationStateMachine,
                entitlementStateMachine, redisLock, storeCacheSyncSupport,
                outboxPublisherProvider == null ? null : outboxPublisherProvider.getIfAvailable(),
                transactionManager == null ? null : new TransactionTemplate(transactionManager));
    }

    ReservationLifecycleServiceImpl(ShopReservationMapper reservationMapper,
                                    ShopPackageEntitlementMapper entitlementMapper,
                                    ShopStoreSlotMapper slotMapper,
                                    ReservationStateMachine reservationStateMachine,
                                    EntitlementStateMachine entitlementStateMachine,
                                    RedisLock redisLock,
                                    StoreCacheSyncSupport storeCacheSyncSupport,
                                    IFulfillmentOutboxPublisher outboxPublisher,
                                    TransactionTemplate transactionTemplate) {
        this.reservationMapper = reservationMapper;
        this.entitlementMapper = entitlementMapper;
        this.slotMapper = slotMapper;
        this.reservationStateMachine = reservationStateMachine;
        this.entitlementStateMachine = entitlementStateMachine;
        this.redisLock = redisLock;
        this.storeCacheSyncSupport = storeCacheSyncSupport;
        this.outboxPublisher = outboxPublisher;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public void cancelReservationByUser(Long userId, Long reservationId, String reason) {
        ShopReservation snapshot = reservationMapper.selectById(reservationId);
        if (snapshot == null || !Objects.equals(snapshot.getUserId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "预约记录不存在或无权操作");
        }
        // 重复取消按幂等成功返回，避免重复释放名额
        if (ReservationStatusEnum.CANCELED.getCode().equals(snapshot.getStatus())) {
            return;
        }
        ShopPackageEntitlement entitlement = entitlementMapper.selectById(snapshot.getEntitlementId());
        if (entitlement == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "关联套餐权益不存在");
        }
        validateCancelDeadline(snapshot, entitlement);

        String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(snapshot.getEntitlementId());
        boolean locked = redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS);
        if (!locked) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "当前预约正在处理中，请稍后重试");
        }
        try {
            boolean released = Boolean.TRUE.equals(executeInTransaction(
                    () -> doCancelInTx(reservationId, StringUtils.defaultIfBlank(reason, "顾客自主取消"), true)));
            if (released) {
                syncSlotRemainQuietly(snapshot.getSlotId());
            }
        } finally {
            redisLock.unLock(lockKey);
        }
    }

    @Override
    public boolean cancelReservationForRefund(Long reservationId, String reason) {
        ShopReservation snapshot = reservationMapper.selectById(reservationId);
        if (snapshot == null || !ReservationStatusEnum.RESERVED.getCode().equals(snapshot.getStatus())) {
            return false;
        }
        boolean released = doCancelInTx(reservationId, StringUtils.defaultIfBlank(reason, "订单申请退款自动取消"), false);
        if (released) {
            syncSlotRemainQuietly(snapshot.getSlotId());
        }
        return released;
    }

    @Override
    public boolean handleNoShowTimeout(Long reservationId) {
        if (reservationId == null) {
            return false;
        }
        ShopReservation snapshot = reservationMapper.selectById(reservationId);
        if (snapshot == null || !ReservationStatusEnum.RESERVED.getCode().equals(snapshot.getStatus())) {
            // 已核销或已取消，幂等忽略
            return false;
        }

        String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(snapshot.getEntitlementId());
        boolean locked = redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS);
        if (!locked) {
            throw new IllegalStateException("获取爽约处理权益锁失败，将由消息队列重试, reservationId=" + reservationId);
        }
        try {
            return Boolean.TRUE.equals(executeInTransaction(() -> doNoShowInTx(reservationId)));
        } finally {
            redisLock.unLock(lockKey);
        }
    }

    private boolean doCancelInTx(Long reservationId, String reason, boolean restoreEntitlementToUnused) {
        ShopReservation reservation = reservationMapper.selectById(reservationId);
        if (reservation == null) {
            return false;
        }
        if (ReservationStatusEnum.CANCELED.getCode().equals(reservation.getStatus())) {
            return false;
        }
        reservationStateMachine.validateTransition(reservation.getStatus(), ReservationStatusEnum.CANCELED,
                "当前预约状态不可取消（当前状态：" + reservation.getStatus() + "）");

        Date now = new Date();
        LambdaUpdateWrapper<ShopReservation> rsvWrapper = Wrappers.lambdaUpdate(ShopReservation.class)
                .eq(ShopReservation::getId, reservationId)
                .set(ShopReservation::getStatus, ReservationStatusEnum.CANCELED.getCode())
                .set(ShopReservation::getCancelReason, reason)
                .set(ShopReservation::getCancelTime, now)
                .set(ShopReservation::getUpdateTime, now);
        reservationStateMachine.applyExpectedStatus(rsvWrapper, ReservationStatusEnum.RESERVED);
        if (reservationMapper.update(null, rsvWrapper) != 1) {
            // 并发下已被核销或已被另一线程取消，绝不重复释位
            return false;
        }

        // 条件释放门店时段名额
        slotMapper.tryReleaseSlot(reservation.getSlotId());

        if (restoreEntitlementToUnused) {
            LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, reservation.getEntitlementId())
                    .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.UNUSED.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.RESERVED);
            if (entitlementMapper.update(null, entWrapper) != 1) {
                throw new BusinessException(ReturnCodeEnum.ERROR, "套餐权益状态恢复失败，请重试");
            }
        }

        // 事务内写入 Outbox 本地消息：取消提醒 + 触发候补顺延转正
        publishCancelAndPromoteOutbox(reservation);
        return true;
    }

    private boolean doNoShowInTx(Long reservationId) {
        ShopReservation reservation = reservationMapper.selectById(reservationId);
        if (reservation == null || !ReservationStatusEnum.RESERVED.getCode().equals(reservation.getStatus())) {
            return false;
        }
        Date now = new Date();
        LambdaUpdateWrapper<ShopReservation> rsvWrapper = Wrappers.lambdaUpdate(ShopReservation.class)
                .eq(ShopReservation::getId, reservationId)
                .set(ShopReservation::getStatus, ReservationStatusEnum.NO_SHOW.getCode())
                .set(ShopReservation::getUpdateTime, now);
        reservationStateMachine.applyExpectedStatus(rsvWrapper, ReservationStatusEnum.RESERVED);
        if (reservationMapper.update(null, rsvWrapper) != 1) {
            return false;
        }

        ShopPackageEntitlement entitlement = entitlementMapper.selectById(reservation.getEntitlementId());
        if (entitlement != null && EntitlementStatusEnum.RESERVED.getCode().equals(entitlement.getStatus())) {
            EntitlementStatusEnum targetEntStatus = (entitlement.getExpireTime() != null && entitlement.getExpireTime().before(now))
                    ? EntitlementStatusEnum.EXPIRED
                    : EntitlementStatusEnum.UNUSED;
            LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, entitlement.getId())
                    .set(ShopPackageEntitlement::getStatus, targetEntStatus.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.RESERVED);
            entitlementMapper.update(null, entWrapper);
        }

        if (outboxPublisher != null) {
            Map<String, Object> payload = new HashMap<>();
            payload.put("reservationId", reservation.getId());
            payload.put("reservationNo", reservation.getReservationNo());
            payload.put("entitlementId", reservation.getEntitlementId());
            payload.put("userId", reservation.getUserId());
            payload.put("storeId", reservation.getStoreId());
            payload.put("slotId", reservation.getSlotId());
            payload.put("eventType", "RESERVATION_NO_SHOW");
            outboxPublisher.saveOutboxMessage(
                    "RSV_NO_SHOW_NOTIFY:" + reservation.getId(),
                    LocalMessageTopics.RESERVATION_REMIND,
                    String.valueOf(reservation.getId()),
                    MQConstants.FULFILLMENT_DIRECT_EXCHANGE,
                    MQConstants.FULFILLMENT_REMIND_ROUTING,
                    JSON.toJSONString(payload),
                    0);
        }
        log.info("预约超时爽约处理完成, reservationId={}, entitlementId={}",
                reservation.getId(), reservation.getEntitlementId());
        return true;
    }

    private void publishCancelAndPromoteOutbox(ShopReservation reservation) {
        if (outboxPublisher == null) {
            return;
        }
        String bizId = String.valueOf(reservation.getId());
        Map<String, Object> notifyPayload = new HashMap<>();
        notifyPayload.put("reservationId", reservation.getId());
        notifyPayload.put("reservationNo", reservation.getReservationNo());
        notifyPayload.put("entitlementId", reservation.getEntitlementId());
        notifyPayload.put("userId", reservation.getUserId());
        notifyPayload.put("storeId", reservation.getStoreId());
        notifyPayload.put("slotId", reservation.getSlotId());
        notifyPayload.put("eventType", "RESERVATION_CANCELED");

        outboxPublisher.saveOutboxMessage(
                "RSV_CANCELED_REMIND:" + reservation.getId(),
                LocalMessageTopics.RESERVATION_REMIND,
                bizId,
                MQConstants.FULFILLMENT_DIRECT_EXCHANGE,
                MQConstants.FULFILLMENT_REMIND_ROUTING,
                JSON.toJSONString(notifyPayload),
                0);

        // 名额释放后触发候补队列顺延转正事件
        Map<String, Object> promotePayload = Map.of(
                "slotId", reservation.getSlotId(),
                "storeId", reservation.getStoreId(),
                "triggerReservationId", reservation.getId(),
                "triggerType", "CANCEL_RELEASE");
        outboxPublisher.saveOutboxMessage(
                "WAITLIST_PROMOTE:CANCEL:" + reservation.getId(),
                LocalMessageTopics.RESERVATION_WAITLIST_PROMOTE,
                String.valueOf(reservation.getSlotId()),
                MQConstants.FULFILLMENT_DIRECT_EXCHANGE,
                MQConstants.FULFILLMENT_WAITLIST_ROUTING,
                JSON.toJSONString(promotePayload),
                0);
    }

    private void validateCancelDeadline(ShopReservation reservation, ShopPackageEntitlement entitlement) {
        int deadlineMinutes = entitlement.getCancelDeadlineMinutes() == null ? 120 : entitlement.getCancelDeadlineMinutes();
        LocalDateTime slotStart = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotStartTime());
        LocalDateTime cancelDeadline = slotStart.minusMinutes(deadlineMinutes);
        if (LocalDateTime.now().isAfter(cancelDeadline)) {
            throw new BusinessException(ReturnCodeEnum.ERROR,
                    "已超过允许取消截止时间（需提前 " + deadlineMinutes + " 分钟取消）");
        }
    }

    private void syncSlotRemainQuietly(Long slotId) {
        try {
            ShopStoreSlot latest = slotMapper.selectById(slotId);
            if (latest != null) {
                storeCacheSyncSupport.syncSlotRemainCounter(latest);
            }
        } catch (Exception e) {
            log.warn("取消释位后刷新 Redis 余量快照失败（将由定时对账修复）, slotId={}", slotId, e);
        }
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }
}
