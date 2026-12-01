package com.wayn.domain.fulfillment.service.impl;

import cn.hutool.core.util.IdUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopWaitlistRecord;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationSourceEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.enums.WaitlistStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopWaitlistRecordMapper;
import com.wayn.domain.api.fulfillment.request.WaitlistJoinReqVO;
import com.wayn.domain.api.fulfillment.response.WaitlistResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.message.core.constant.MQConstants;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 约满候补排队服务实现（基于 Redis ZSet 按申请毫秒时间戳严格 FIFO 排队）。
 * 名额释放或商家临时加号后，通过 Lua 原子 {@code ZPOPMIN} 弹出队首候补记录并顺延转正；
 * 若队首权益已失效则自动跳过顺延下一位；若扣减名额竞争失败则原时间戳放回 ZSet 保持公平顺序。
 */
@Slf4j
@Service
public class WaitlistServiceImpl implements IWaitlistService {

    private static final int MAX_PROMOTE_SCAN_ATTEMPTS = 20;
    private static final int PRE_REMIND_BEFORE_MINUTES = 60;

    private final ShopWaitlistRecordMapper waitlistMapper;
    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopStoreMapper storeMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final ShopReservationMapper reservationMapper;
    private final EntitlementStateMachine entitlementStateMachine;
    private final RedisCache redisCache;
    private final RedisLock redisLock;
    private final StoreCacheSyncSupport storeCacheSyncSupport;
    private final IFulfillmentOutboxPublisher outboxPublisher;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public WaitlistServiceImpl(ShopWaitlistRecordMapper waitlistMapper,
                               ShopPackageEntitlementMapper entitlementMapper,
                               ShopStoreMapper storeMapper,
                               ShopStoreSlotMapper slotMapper,
                               ShopReservationMapper reservationMapper,
                               EntitlementStateMachine entitlementStateMachine,
                               RedisCache redisCache,
                               RedisLock redisLock,
                               StoreCacheSyncSupport storeCacheSyncSupport,
                               ObjectProvider<IFulfillmentOutboxPublisher> outboxPublisherProvider,
                               PlatformTransactionManager transactionManager) {
        this(waitlistMapper, entitlementMapper, storeMapper, slotMapper, reservationMapper,
                entitlementStateMachine, redisCache, redisLock, storeCacheSyncSupport,
                outboxPublisherProvider == null ? null : outboxPublisherProvider.getIfAvailable(),
                transactionManager == null ? null : new TransactionTemplate(transactionManager));
    }

    WaitlistServiceImpl(ShopWaitlistRecordMapper waitlistMapper,
                        ShopPackageEntitlementMapper entitlementMapper,
                        ShopStoreMapper storeMapper,
                        ShopStoreSlotMapper slotMapper,
                        ShopReservationMapper reservationMapper,
                        EntitlementStateMachine entitlementStateMachine,
                        RedisCache redisCache,
                        RedisLock redisLock,
                        StoreCacheSyncSupport storeCacheSyncSupport,
                        IFulfillmentOutboxPublisher outboxPublisher,
                        TransactionTemplate transactionTemplate) {
        this.waitlistMapper = waitlistMapper;
        this.entitlementMapper = entitlementMapper;
        this.storeMapper = storeMapper;
        this.slotMapper = slotMapper;
        this.reservationMapper = reservationMapper;
        this.entitlementStateMachine = entitlementStateMachine;
        this.redisCache = redisCache;
        this.redisLock = redisLock;
        this.storeCacheSyncSupport = storeCacheSyncSupport;
        this.outboxPublisher = outboxPublisher;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public WaitlistResVO joinWaitlist(Long userId, WaitlistJoinReqVO reqVO) {
        ShopPackageEntitlement entitlement = entitlementMapper.selectById(reqVO.getEntitlementId());
        if (entitlement == null || !Objects.equals(entitlement.getUserId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "套餐权益不存在或无权使用");
        }
        entitlementStateMachine.validateTransition(entitlement.getStatus(), EntitlementStatusEnum.WAITLISTED,
                "当前套餐券状态不可加入候补");
        if (entitlement.getExpireTime() != null && entitlement.getExpireTime().before(new Date())) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券已过期");
        }
        validateApplicableStore(entitlement, reqVO.getStoreId());

        ShopStore store = storeMapper.selectOne(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getId, reqVO.getStoreId())
                .eq(ShopStore::getDelFlag, false)
                .eq(ShopStore::getStatus, 1));
        if (store == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "所选门店不存在或已停业");
        }

        ShopStoreSlot slot = slotMapper.selectById(reqVO.getSlotId());
        if (slot == null || !Objects.equals(slot.getStoreId(), reqVO.getStoreId()) || !Objects.equals(slot.getStatus(), 1)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "目标时段不可候补");
        }
        if (!LocalDateTime.of(slot.getSlotDate(), slot.getStartTime()).isAfter(LocalDateTime.now())) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "目标时段已开始或过期");
        }
        if (slot.remainCapacity() > 0) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "当前时段仍有剩余名额，请直接预约");
        }

        String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(entitlement.getId());
        boolean locked = redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS);
        if (!locked) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "操作过于频繁，请稍后重试");
        }
        ShopWaitlistRecord record;
        try {
            record = executeInTransaction(() -> doJoinWaitlistInTx(entitlement, slot));
        } finally {
            redisLock.unLock(lockKey);
        }

        String zsetKey = RedisKeyEnum.SLOT_WAITLIST_ZSET.getKey(slot.getId());
        redisCache.zAddIfAbsent(zsetKey, String.valueOf(record.getId()), record.getJoinTimeMillis());
        return toWaitlistResVO(record, entitlement.getGoodsName(), store, slot);
    }

    @Override
    public void cancelWaitlistByUser(Long userId, Long waitlistId) {
        ShopWaitlistRecord record = waitlistMapper.selectById(waitlistId);
        if (record == null || !Objects.equals(record.getUserId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "候补记录不存在或无权操作");
        }
        if (WaitlistStatusEnum.CANCELED.getCode().equals(record.getStatus())) {
            return;
        }
        String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(record.getEntitlementId());
        boolean locked = redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS);
        if (!locked) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "当前候补正在处理中，请稍后重试");
        }
        try {
            executeInTransaction(() -> doCancelWaitlistInTx(record.getId(), true));
        } finally {
            redisLock.unLock(lockKey);
        }
        redisCache.deleteZsetObject(RedisKeyEnum.SLOT_WAITLIST_ZSET.getKey(record.getSlotId()), String.valueOf(record.getId()));
    }

    @Override
    public boolean cancelWaitlistForRefund(Long entitlementId) {
        ShopWaitlistRecord waiting = waitlistMapper.selectOne(Wrappers.lambdaQuery(ShopWaitlistRecord.class)
                .eq(ShopWaitlistRecord::getEntitlementId, entitlementId)
                .eq(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.WAITING.getCode())
                .last("limit 1"));
        if (waiting == null) {
            return false;
        }
        boolean canceled = doCancelWaitlistInTx(waiting.getId(), false);
        if (canceled) {
            redisCache.deleteZsetObject(RedisKeyEnum.SLOT_WAITLIST_ZSET.getKey(waiting.getSlotId()),
                    String.valueOf(waiting.getId()));
        }
        return canceled;
    }

    @Override
    public List<WaitlistResVO> listUserWaitlist(Long userId) {
        List<ShopWaitlistRecord> records = waitlistMapper.selectList(Wrappers.lambdaQuery(ShopWaitlistRecord.class)
                .eq(ShopWaitlistRecord::getUserId, userId)
                .orderByDesc(ShopWaitlistRecord::getCreateTime));
        if (CollectionUtils.isEmpty(records)) {
            return Collections.emptyList();
        }
        Map<Long, ShopPackageEntitlement> entMap = entitlementMapper.selectBatchIds(
                records.stream().map(ShopWaitlistRecord::getEntitlementId).distinct().toList()).stream()
                .collect(Collectors.toMap(ShopPackageEntitlement::getId, Function.identity(), (a, b) -> a));
        Map<Long, ShopStore> storeMap = storeMapper.selectBatchIds(
                records.stream().map(ShopWaitlistRecord::getStoreId).distinct().toList()).stream()
                .collect(Collectors.toMap(ShopStore::getId, Function.identity(), (a, b) -> a));
        Map<Long, ShopStoreSlot> slotMap = slotMapper.selectBatchIds(
                records.stream().map(ShopWaitlistRecord::getSlotId).distinct().toList()).stream()
                .collect(Collectors.toMap(ShopStoreSlot::getId, Function.identity(), (a, b) -> a));

        return records.stream().map(r -> {
            ShopPackageEntitlement ent = entMap.get(r.getEntitlementId());
            return toWaitlistResVO(r, ent == null ? null : ent.getGoodsName(),
                    storeMap.get(r.getStoreId()), slotMap.get(r.getSlotId()));
        }).toList();
    }

    @Override
    public Long promoteNextForSlot(Long slotId) {
        if (slotId == null) {
            return null;
        }
        ShopStoreSlot slot = slotMapper.selectById(slotId);
        if (slot == null || !Objects.equals(slot.getStatus(), 1)
                || !LocalDateTime.of(slot.getSlotDate(), slot.getStartTime()).isAfter(LocalDateTime.now())) {
            return null;
        }

        String zsetKey = RedisKeyEnum.SLOT_WAITLIST_ZSET.getKey(slotId);
        for (int attempt = 0; attempt < MAX_PROMOTE_SCAN_ATTEMPTS; attempt++) {
            Object popped = redisCache.luaPopMinWaitlist(zsetKey);
            if (popped == null) {
                return null;
            }
            Long waitlistId = parseLongSafely(popped);
            if (waitlistId == null) {
                continue;
            }
            ShopWaitlistRecord record = waitlistMapper.selectById(waitlistId);
            if (record == null || !WaitlistStatusEnum.WAITING.getCode().equals(record.getStatus())) {
                continue;
            }

            String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(record.getEntitlementId());
            boolean locked = redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS);
            if (!locked) {
                // 未拿到权益锁，按原时间戳放回 ZSet 保持排队公平性
                redisCache.zAddIfAbsent(zsetKey, String.valueOf(record.getId()), record.getJoinTimeMillis());
                return null;
            }
            try {
                PromoteOutcome outcome = executeInTransaction(() -> doPromoteSingleInTx(record.getId(), slot));
                if (outcome.promotedReservationId() != null) {
                    syncSlotRemainQuietly(slotId);
                    log.info("候补自动顺延转正成功, slotId={}, waitlistId={}, reservationId={}",
                            slotId, record.getId(), outcome.promotedReservationId());
                    return outcome.promotedReservationId();
                }
                if (outcome.requeueToZset()) {
                    // 名额被并发抢走，按原始入队时间放回 ZSet 队首等待下一次释放
                    redisCache.zAddIfAbsent(zsetKey, String.valueOf(record.getId()), record.getJoinTimeMillis());
                    return null;
                }
                // 当前队首候补已失效（过期/退款/已取消），继续顺延下一位
            } finally {
                redisLock.unLock(lockKey);
            }
        }
        return null;
    }

    private ShopWaitlistRecord doJoinWaitlistInTx(ShopPackageEntitlement entitlement, ShopStoreSlot slot) {
        Date now = new Date();
        LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                .eq(ShopPackageEntitlement::getId, entitlement.getId())
                .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.WAITLISTED.getCode())
                .set(ShopPackageEntitlement::getUpdateTime, now);
        entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.UNUSED);
        if (entitlementMapper.update(null, entWrapper) != 1) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券状态已变更，无法加入候补");
        }

        ShopWaitlistRecord record = new ShopWaitlistRecord();
        record.setWaitlistNo("WTL" + IdUtil.getSnowflakeNextIdStr());
        record.setEntitlementId(entitlement.getId());
        record.setUserId(entitlement.getUserId());
        record.setStoreId(slot.getStoreId());
        record.setSlotId(slot.getId());
        record.setStatus(WaitlistStatusEnum.WAITING.getCode());
        record.setJoinTimeMillis(System.currentTimeMillis());
        record.setCreateTime(now);
        record.setUpdateTime(now);
        waitlistMapper.insert(record);
        return record;
    }

    private boolean doCancelWaitlistInTx(Long waitlistId, boolean restoreEntitlement) {
        ShopWaitlistRecord record = waitlistMapper.selectById(waitlistId);
        if (record == null || !WaitlistStatusEnum.WAITING.getCode().equals(record.getStatus())) {
            return false;
        }
        Date now = new Date();
        int updated = waitlistMapper.update(null, Wrappers.lambdaUpdate(ShopWaitlistRecord.class)
                .eq(ShopWaitlistRecord::getId, waitlistId)
                .eq(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.WAITING.getCode())
                .set(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.CANCELED.getCode())
                .set(ShopWaitlistRecord::getUpdateTime, now));
        if (updated != 1) {
            return false;
        }
        if (restoreEntitlement) {
            LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                    .eq(ShopPackageEntitlement::getId, record.getEntitlementId())
                    .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.UNUSED.getCode())
                    .set(ShopPackageEntitlement::getUpdateTime, now);
            entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.WAITLISTED);
            entitlementMapper.update(null, entWrapper);
        }
        return true;
    }

    private PromoteOutcome doPromoteSingleInTx(Long waitlistId, ShopStoreSlot slot) {
        ShopWaitlistRecord record = waitlistMapper.selectById(waitlistId);
        if (record == null || !WaitlistStatusEnum.WAITING.getCode().equals(record.getStatus())) {
            return PromoteOutcome.skipInvalid();
        }
        Date now = new Date();
        ShopPackageEntitlement entitlement = entitlementMapper.selectById(record.getEntitlementId());
        if (entitlement == null
                || !EntitlementStatusEnum.WAITLISTED.getCode().equals(entitlement.getStatus())
                || (entitlement.getExpireTime() != null && entitlement.getExpireTime().before(now))) {
            waitlistMapper.update(null, Wrappers.lambdaUpdate(ShopWaitlistRecord.class)
                    .eq(ShopWaitlistRecord::getId, waitlistId)
                    .eq(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.WAITING.getCode())
                    .set(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.EXPIRED.getCode())
                    .set(ShopWaitlistRecord::getUpdateTime, now));
            return PromoteOutcome.skipInvalid();
        }

        // 扣减时段名额（若已被他人抢先占位，则放回 ZSet 等待下次释放）
        if (slotMapper.tryBookSlot(slot.getId()) != 1) {
            return PromoteOutcome.requeue();
        }

        LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                .eq(ShopPackageEntitlement::getId, entitlement.getId())
                .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.RESERVED.getCode())
                .set(ShopPackageEntitlement::getUpdateTime, now);
        entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.WAITLISTED);
        if (entitlementMapper.update(null, entWrapper) != 1) {
            throw new IllegalStateException("候补转正更新权益状态失败, entitlementId=" + entitlement.getId());
        }

        ShopReservation reservation = new ShopReservation();
        reservation.setReservationNo("RSV" + IdUtil.getSnowflakeNextIdStr());
        reservation.setEntitlementId(entitlement.getId());
        reservation.setUserId(entitlement.getUserId());
        reservation.setStoreId(slot.getStoreId());
        reservation.setSlotId(slot.getId());
        reservation.setSlotDate(slot.getSlotDate());
        reservation.setSlotStartTime(slot.getStartTime());
        reservation.setSlotEndTime(slot.getEndTime());
        reservation.setVerifyCode("SF" + IdUtil.fastSimpleUUID().substring(0, 10).toUpperCase());
        reservation.setStatus(ReservationStatusEnum.RESERVED.getCode());
        reservation.setSourceType(ReservationSourceEnum.WAITLIST_PROMOTE.getCode());
        reservation.setCreateTime(now);
        reservation.setUpdateTime(now);
        reservationMapper.insert(reservation);

        waitlistMapper.update(null, Wrappers.lambdaUpdate(ShopWaitlistRecord.class)
                .eq(ShopWaitlistRecord::getId, waitlistId)
                .eq(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.WAITING.getCode())
                .set(ShopWaitlistRecord::getStatus, WaitlistStatusEnum.PROMOTED.getCode())
                .set(ShopWaitlistRecord::getPromotedReservationId, reservation.getId())
                .set(ShopWaitlistRecord::getUpdateTime, now));

        publishPromotedOutboxMessages(reservation, entitlement);
        return PromoteOutcome.promoted(reservation.getId());
    }

    private void publishPromotedOutboxMessages(ShopReservation reservation, ShopPackageEntitlement entitlement) {
        if (outboxPublisher == null) {
            return;
        }
        String bizId = String.valueOf(reservation.getId());
        Map<String, Object> payload = new HashMap<>();
        payload.put("reservationId", reservation.getId());
        payload.put("reservationNo", reservation.getReservationNo());
        payload.put("entitlementId", reservation.getEntitlementId());
        payload.put("userId", reservation.getUserId());
        payload.put("storeId", reservation.getStoreId());
        payload.put("slotId", reservation.getSlotId());
        payload.put("eventType", "RESERVATION_WAITLIST_PROMOTED");

        outboxPublisher.saveOutboxMessage(
                "RSV_PROMOTED_REMIND:" + reservation.getId(),
                LocalMessageTopics.RESERVATION_REMIND,
                bizId,
                MQConstants.FULFILLMENT_DIRECT_EXCHANGE,
                MQConstants.FULFILLMENT_REMIND_ROUTING,
                JSON.toJSONString(payload),
                0);

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime slotStart = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotStartTime());
        long preRemindMs = Duration.between(now, slotStart.minusMinutes(PRE_REMIND_BEFORE_MINUTES)).toMillis();
        if (preRemindMs > 0 && preRemindMs <= Integer.MAX_VALUE) {
            payload.put("eventType", "RESERVATION_PRE_REMIND");
            outboxPublisher.saveOutboxMessage(
                    "RSV_PRE_REMIND:" + reservation.getId(),
                    LocalMessageTopics.RESERVATION_PRE_REMIND_DELAY,
                    bizId,
                    MQConstants.ORDER_DELAY_EXCHANGE,
                    MQConstants.FULFILLMENT_PRE_REMIND_DELAY_ROUTING,
                    JSON.toJSONString(payload),
                    (int) preRemindMs);
        }

        int graceMinutes = entitlement.getNoShowGraceMinutes() == null ? 30 : entitlement.getNoShowGraceMinutes();
        LocalDateTime deadline = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotEndTime())
                .plusMinutes(graceMinutes);
        long noShowMs = Math.max(1000L, Duration.between(now, deadline).toMillis());
        if (noShowMs <= Integer.MAX_VALUE) {
            payload.put("eventType", "RESERVATION_NO_SHOW_CHECK");
            outboxPublisher.saveOutboxMessage(
                    "RSV_NO_SHOW:" + reservation.getId(),
                    LocalMessageTopics.RESERVATION_NO_SHOW_DELAY,
                    bizId,
                    MQConstants.ORDER_DELAY_EXCHANGE,
                    MQConstants.FULFILLMENT_NOSHOW_DELAY_ROUTING,
                    JSON.toJSONString(payload),
                    (int) noShowMs);
        }
    }

    private void validateApplicableStore(ShopPackageEntitlement ent, Long storeId) {
        if (StringUtils.isBlank(ent.getApplicableStoreIds())) {
            return;
        }
        Set<Long> allowed = Arrays.stream(ent.getApplicableStoreIds().split(","))
                .map(String::trim)
                .filter(StringUtils::isNotBlank)
                .map(Long::valueOf)
                .collect(Collectors.toSet());
        if (!allowed.contains(storeId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券不适用于所选门店");
        }
    }

    private WaitlistResVO toWaitlistResVO(ShopWaitlistRecord r, String goodsName, ShopStore store, ShopStoreSlot slot) {
        WaitlistResVO vo = new WaitlistResVO();
        vo.setId(r.getId());
        vo.setWaitlistNo(r.getWaitlistNo());
        vo.setEntitlementId(r.getEntitlementId());
        vo.setGoodsName(goodsName);
        vo.setStoreId(r.getStoreId());
        vo.setStoreName(store == null ? null : store.getName());
        vo.setSlotId(r.getSlotId());
        if (slot != null) {
            vo.setSlotDate(slot.getSlotDate());
            vo.setSlotStartTime(slot.getStartTime());
            vo.setSlotEndTime(slot.getEndTime());
        }
        vo.setStatus(r.getStatus());
        vo.setPromotedReservationId(r.getPromotedReservationId());
        vo.setCreateTime(r.getCreateTime());
        if (WaitlistStatusEnum.WAITING.getCode().equals(r.getStatus())) {
            String zsetKey = RedisKeyEnum.SLOT_WAITLIST_ZSET.getKey(r.getSlotId());
            Long rank = redisCache.zRank(zsetKey, String.valueOf(r.getId()));
            vo.setRankPosition(rank == null ? null : rank + 1);
            vo.setTotalWaiting(redisCache.zCard(zsetKey));
        }
        return vo;
    }

    private void syncSlotRemainQuietly(Long slotId) {
        try {
            ShopStoreSlot latest = slotMapper.selectById(slotId);
            if (latest != null) {
                storeCacheSyncSupport.syncSlotRemainCounter(latest);
            }
        } catch (Exception e) {
            log.warn("候补转正后刷新 Redis 余量快照失败, slotId={}", slotId, e);
        }
    }

    private Long parseLongSafely(Object raw) {
        try {
            return Long.valueOf(String.valueOf(raw).replace("\"", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    private record PromoteOutcome(Long promotedReservationId, boolean requeueToZset) {
        static PromoteOutcome promoted(Long reservationId) {
            return new PromoteOutcome(reservationId, false);
        }

        static PromoteOutcome requeue() {
            return new PromoteOutcome(null, true);
        }

        static PromoteOutcome skipInvalid() {
            return new PromoteOutcome(null, false);
        }
    }
}
