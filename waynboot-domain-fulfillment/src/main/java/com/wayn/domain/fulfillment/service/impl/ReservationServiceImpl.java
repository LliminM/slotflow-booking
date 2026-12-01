package com.wayn.domain.fulfillment.service.impl;

import cn.hutool.core.util.IdUtil;
import com.alibaba.fastjson.JSON;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationSourceEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.request.ReservationCreateReqVO;
import com.wayn.domain.api.fulfillment.response.ReservationResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.fulfillment.service.IReservationService;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.support.SlotReservationRateLimiter;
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
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 顾客分时段预约核心服务实现。
 *
 * <p>显式保留两版可切换、可量化压测对比的并发演进实现：
 * <ul>
 *   <li><b>V1_MYSQL_CAS（基准版）</b>：直接进入 MySQL 事务执行条件扣减 {@code booked_count < total_capacity}
 *       + 权益 CAS {@code UNUSED -> RESERVED}，高并发下可复现热点行锁竞争；</li>
 *   <li><b>V2_REDIS_LUA（高并发版，默认）</b>：前置双层 Redis Lua 令牌桶防刷 + 单段 Lua 原子校验
 *       （防同权益并发抢占 + 校验/预扣时段余量），拦截绝大部分无效流量不打 MySQL；
 *       若 DB 落库失败则按 {@code requestId} 精确原子回滚 Redis 预占名额；
 *       若 Redis 未预热或异常，自动平滑降级为 MySQL 条件更新兜底。</li>
 * </ul>
 */
@Slf4j
@Service
public class ReservationServiceImpl implements IReservationService {

    public static final String MODE_V1_MYSQL_CAS = "V1_MYSQL_CAS";
    public static final String MODE_V2_REDIS_LUA = "V2_REDIS_LUA";
    public static final String MODE_V2_FALLBACK_MYSQL = "V2_FALLBACK_MYSQL";

    private static final long LUA_SUCCESS = 1L;
    private static final long LUA_SLOT_FULL = -1L;
    private static final long LUA_NOT_WARMED = -2L;
    private static final long LUA_DUPLICATE_HOLD = -3L;
    private static final int PRE_REMIND_BEFORE_MINUTES = 60;

    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopStoreMapper storeMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final ShopReservationMapper reservationMapper;
    private final EntitlementStateMachine entitlementStateMachine;
    private final SlotReservationRateLimiter rateLimiter;
    private final RedisCache redisCache;
    private final StoreCacheSyncSupport storeCacheSyncSupport;
    private final IFulfillmentOutboxPublisher outboxPublisher;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public ReservationServiceImpl(ShopPackageEntitlementMapper entitlementMapper,
                                  ShopStoreMapper storeMapper,
                                  ShopStoreSlotMapper slotMapper,
                                  ShopReservationMapper reservationMapper,
                                  EntitlementStateMachine entitlementStateMachine,
                                  SlotReservationRateLimiter rateLimiter,
                                  RedisCache redisCache,
                                  StoreCacheSyncSupport storeCacheSyncSupport,
                                  ObjectProvider<IFulfillmentOutboxPublisher> outboxPublisherProvider,
                                  PlatformTransactionManager transactionManager) {
        this(entitlementMapper, storeMapper, slotMapper, reservationMapper, entitlementStateMachine,
                rateLimiter, redisCache, storeCacheSyncSupport,
                outboxPublisherProvider == null ? null : outboxPublisherProvider.getIfAvailable(),
                transactionManager == null ? null : new TransactionTemplate(transactionManager));
    }

    ReservationServiceImpl(ShopPackageEntitlementMapper entitlementMapper,
                           ShopStoreMapper storeMapper,
                           ShopStoreSlotMapper slotMapper,
                           ShopReservationMapper reservationMapper,
                           EntitlementStateMachine entitlementStateMachine,
                           SlotReservationRateLimiter rateLimiter,
                           RedisCache redisCache,
                           StoreCacheSyncSupport storeCacheSyncSupport,
                           IFulfillmentOutboxPublisher outboxPublisher,
                           TransactionTemplate transactionTemplate) {
        this.entitlementMapper = entitlementMapper;
        this.storeMapper = storeMapper;
        this.slotMapper = slotMapper;
        this.reservationMapper = reservationMapper;
        this.entitlementStateMachine = entitlementStateMachine;
        this.rateLimiter = rateLimiter;
        this.redisCache = redisCache;
        this.storeCacheSyncSupport = storeCacheSyncSupport;
        this.outboxPublisher = outboxPublisher;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public ReservationResVO createReservation(Long userId, ReservationCreateReqVO reqVO) {
        if (userId == null || reqVO == null || reqVO.getEntitlementId() == null
                || reqVO.getStoreId() == null || reqVO.getSlotId() == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "预约参数不完整");
        }

        // 1. 业务规则前置校验（权益归属/状态/有效期、适用门店、时段有效与未过开场时间）
        ShopPackageEntitlement entitlement = requireBookableEntitlement(userId, reqVO.getEntitlementId(), reqVO.getStoreId());
        ShopStore store = requireActiveStore(reqVO.getStoreId());
        ShopStoreSlot slot = requireBookableSlot(reqVO.getSlotId(), reqVO.getStoreId());

        String requestedMode = StringUtils.defaultIfBlank(reqVO.getMode(), MODE_V2_REDIS_LUA).trim().toUpperCase();
        if (MODE_V1_MYSQL_CAS.equals(requestedMode)) {
            ShopReservation reservation = executeInTransaction(
                    () -> persistReservationInTx(entitlement, slot, ReservationSourceEnum.DIRECT));
            syncRedisCounterAfterV1(slot.getId());
            return buildReservationResVO(reservation, entitlement.getGoodsName(), store, MODE_V1_MYSQL_CAS);
        }

        // 2. V2 高并发路径：双层令牌桶防刷
        if (!rateLimiter.allowReserve(slot.getId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ORDER_SUBMIT_ERROR, "当前时段预约人数过多，请稍后重试");
        }

        // 3. V2 高并发路径：Redis Lua 单段原子预占（防超约 + 防同一权益并发多约）
        String remainKey = RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(slot.getId());
        String holdKey = RedisKeyEnum.ENTITLEMENT_HOLD_KEY.getKey(entitlement.getId());
        String requestId = IdUtil.fastSimpleUUID();
        Long luaCode = tryLuaReserve(remainKey, holdKey, requestId);

        if (luaCode != null && luaCode == LUA_SLOT_FULL) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该时段已约满，可点击加入候补排队");
        }
        if (luaCode != null && luaCode == LUA_DUPLICATE_HOLD) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "您的套餐券正在处理预约，请勿重复提交");
        }

        boolean redisPreReserved = luaCode != null && luaCode == LUA_SUCCESS;
        String actualMode = redisPreReserved ? MODE_V2_REDIS_LUA : MODE_V2_FALLBACK_MYSQL;
        if (!redisPreReserved) {
            log.info("时段 Redis 余量快照未预热或不可用，平滑降级至 MySQL 条件更新, slotId={}, code={}",
                    slot.getId(), luaCode);
        }

        try {
            ShopReservation reservation = executeInTransaction(
                    () -> persistReservationInTx(entitlement, slot, ReservationSourceEnum.DIRECT));
            if (redisPreReserved) {
                // DB 权益状态已转为 RESERVED，清理短期并发占位 Key
                redisCache.deleteObject(holdKey);
            } else {
                syncRedisCounterAfterV1(slot.getId());
            }
            return buildReservationResVO(reservation, entitlement.getGoodsName(), store, actualMode);
        } catch (RuntimeException e) {
            if (redisPreReserved) {
                // Redis 预占成功但 MySQL 落库失败：按 requestId 精确回补预扣名额并清除占位
                try {
                    redisCache.luaReleaseSlot(remainKey, holdKey, requestId);
                } catch (Exception releaseEx) {
                    log.error("回滚 Redis 预约预占失败（将由定时对账修复）, slotId={}, entitlementId={}",
                            slot.getId(), entitlement.getId(), releaseEx);
                }
            }
            throw e;
        }
    }

    @Override
    public ReservationResVO getUserReservationDetail(Long userId, Long reservationId) {
        ShopReservation reservation = reservationMapper.selectById(reservationId);
        if (reservation == null || !Objects.equals(reservation.getUserId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "预约记录不存在或无权查看");
        }
        ShopStore store = storeMapper.selectById(reservation.getStoreId());
        ShopPackageEntitlement ent = entitlementMapper.selectById(reservation.getEntitlementId());
        return buildReservationResVO(reservation, ent == null ? null : ent.getGoodsName(), store, null);
    }

    @Override
    public IPage<ReservationResVO> listUserReservations(Page<ReservationResVO> page, Long userId, String status) {
        Page<ShopReservation> entityPage = new Page<>(page.getCurrent(), page.getSize());
        Page<ShopReservation> dbPage = reservationMapper.selectPage(entityPage,
                Wrappers.lambdaQuery(ShopReservation.class)
                        .eq(ShopReservation::getUserId, userId)
                        .eq(StringUtils.isNotBlank(status), ShopReservation::getStatus, status)
                        .orderByDesc(ShopReservation::getCreateTime));

        Page<ReservationResVO> resPage = new Page<>(dbPage.getCurrent(), dbPage.getSize(), dbPage.getTotal());
        List<ShopReservation> records = dbPage.getRecords();
        if (CollectionUtils.isEmpty(records)) {
            resPage.setRecords(Collections.emptyList());
            return resPage;
        }

        List<Long> storeIds = records.stream().map(ShopReservation::getStoreId).filter(Objects::nonNull).distinct().toList();
        Map<Long, ShopStore> storeMap = storeIds.isEmpty() ? Collections.emptyMap()
                : storeMapper.selectBatchIds(storeIds).stream()
                .collect(Collectors.toMap(ShopStore::getId, Function.identity(), (a, b) -> a));

        List<Long> entIds = records.stream().map(ShopReservation::getEntitlementId).filter(Objects::nonNull).distinct().toList();
        Map<Long, ShopPackageEntitlement> entMap = entIds.isEmpty() ? Collections.emptyMap()
                : entitlementMapper.selectBatchIds(entIds).stream()
                .collect(Collectors.toMap(ShopPackageEntitlement::getId, Function.identity(), (a, b) -> a));

        List<ReservationResVO> vos = records.stream()
                .map(r -> {
                    ShopPackageEntitlement ent = entMap.get(r.getEntitlementId());
                    return buildReservationResVO(r, ent == null ? null : ent.getGoodsName(), storeMap.get(r.getStoreId()), null);
                })
                .toList();
        resPage.setRecords(vos);
        return resPage;
    }

    /**
     * 在单一 MySQL 事务内完成名额条件扣减、权益 CAS 锁定、预约单写入与 Outbox 异步事件落库。
     */
    ShopReservation persistReservationInTx(ShopPackageEntitlement entitlement,
                                           ShopStoreSlot slot,
                                           ReservationSourceEnum sourceType) {
        // 1. MySQL 行级条件更新防超卖（最终强一致防线）
        int slotUpdated = slotMapper.tryBookSlot(slot.getId());
        if (slotUpdated != 1) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该时段已约满，可点击加入候补排队");
        }

        // 2. 权益状态 CAS 流转 UNUSED -> RESERVED（防同一张券并发约两个时段）
        Date now = new Date();
        LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                .eq(ShopPackageEntitlement::getId, entitlement.getId())
                .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.RESERVED.getCode())
                .set(ShopPackageEntitlement::getUpdateTime, now);
        entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.UNUSED);
        int entUpdated = entitlementMapper.update(null, entWrapper);
        if (entUpdated != 1) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券状态已变更，请刷新后重试");
        }

        // 3. 插入预约单与唯一核销码
        ShopReservation reservation = new ShopReservation();
        reservation.setReservationNo("RSV" + IdUtil.getSnowflakeNextIdStr());
        reservation.setEntitlementId(entitlement.getId());
        reservation.setUserId(entitlement.getUserId());
        reservation.setStoreId(slot.getStoreId());
        reservation.setSlotId(slot.getId());
        reservation.setSlotDate(slot.getSlotDate());
        reservation.setSlotStartTime(slot.getStartTime());
        reservation.setSlotEndTime(slot.getEndTime());
        reservation.setVerifyCode(generateVerifyCode());
        reservation.setStatus(ReservationStatusEnum.RESERVED.getCode());
        reservation.setSourceType(sourceType.getCode());
        reservation.setCreateTime(now);
        reservation.setUpdateTime(now);
        reservationMapper.insert(reservation);

        // 4. 事务内写入 Outbox 本地消息（预约成功提醒 + 临近到店提醒 + 爽约超时延迟消息）
        publishReservationCreatedOutboxMessages(reservation, entitlement);
        return reservation;
    }

    private void publishReservationCreatedOutboxMessages(ShopReservation reservation,
                                                         ShopPackageEntitlement entitlement) {
        if (outboxPublisher == null) {
            return;
        }
        String bizId = String.valueOf(reservation.getId());
        Map<String, Object> basePayload = new HashMap<>();
        basePayload.put("reservationId", reservation.getId());
        basePayload.put("reservationNo", reservation.getReservationNo());
        basePayload.put("entitlementId", reservation.getEntitlementId());
        basePayload.put("userId", reservation.getUserId());
        basePayload.put("storeId", reservation.getStoreId());
        basePayload.put("slotId", reservation.getSlotId());
        basePayload.put("eventType", "RESERVATION_CREATED");
        String payloadJson = JSON.toJSONString(basePayload);

        // 立即发送预约成功提醒
        outboxPublisher.saveOutboxMessage(
                "RSV_CREATED_REMIND:" + reservation.getId(),
                LocalMessageTopics.RESERVATION_REMIND,
                bizId,
                MQConstants.FULFILLMENT_DIRECT_EXCHANGE,
                MQConstants.FULFILLMENT_REMIND_ROUTING,
                payloadJson,
                0);

        LocalDateTime now = LocalDateTime.now();
        // 开餐前 60 分钟临近到店提醒（若距开场大于 60 分钟则写入延迟消息）
        LocalDateTime slotStart = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotStartTime());
        long preRemindDelayMs = Duration.between(now, slotStart.minusMinutes(PRE_REMIND_BEFORE_MINUTES)).toMillis();
        if (preRemindDelayMs > 0 && preRemindDelayMs <= Integer.MAX_VALUE) {
            basePayload.put("eventType", "RESERVATION_PRE_REMIND");
            outboxPublisher.saveOutboxMessage(
                    "RSV_PRE_REMIND:" + reservation.getId(),
                    LocalMessageTopics.RESERVATION_PRE_REMIND_DELAY,
                    bizId,
                    MQConstants.ORDER_DELAY_EXCHANGE,
                    MQConstants.FULFILLMENT_PRE_REMIND_DELAY_ROUTING,
                    JSON.toJSONString(basePayload),
                    (int) preRemindDelayMs);
        }

        // 爽约超时延迟检测消息（时段结束 + 宽限分钟数）
        int graceMinutes = entitlement.getNoShowGraceMinutes() == null ? 30 : entitlement.getNoShowGraceMinutes();
        LocalDateTime noShowDeadline = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotEndTime())
                .plusMinutes(graceMinutes);
        long noShowDelayMs = Math.max(1000L, Duration.between(now, noShowDeadline).toMillis());
        if (noShowDelayMs <= Integer.MAX_VALUE) {
            basePayload.put("eventType", "RESERVATION_NO_SHOW_CHECK");
            outboxPublisher.saveOutboxMessage(
                    "RSV_NO_SHOW:" + reservation.getId(),
                    LocalMessageTopics.RESERVATION_NO_SHOW_DELAY,
                    bizId,
                    MQConstants.ORDER_DELAY_EXCHANGE,
                    MQConstants.FULFILLMENT_NOSHOW_DELAY_ROUTING,
                    JSON.toJSONString(basePayload),
                    (int) noShowDelayMs);
        }
    }

    private Long tryLuaReserve(String remainKey, String holdKey, String requestId) {
        try {
            return redisCache.luaReserveSlot(remainKey, holdKey, requestId,
                    RedisKeyEnum.ENTITLEMENT_HOLD_KEY.getExpireSecond());
        } catch (Exception e) {
            log.warn("Redis Lua 预占时段名额异常，触发降级, remainKey={}", remainKey, e);
            return LUA_NOT_WARMED;
        }
    }

    private void syncRedisCounterAfterV1(Long slotId) {
        try {
            ShopStoreSlot latest = slotMapper.selectById(slotId);
            if (latest != null) {
                storeCacheSyncSupport.syncSlotRemainCounter(latest);
            }
        } catch (Exception e) {
            log.warn("预约后同步 Redis 余量快照失败（将由定时对账修复）, slotId={}", slotId, e);
        }
    }

    private ShopPackageEntitlement requireBookableEntitlement(Long userId, Long entitlementId, Long storeId) {
        ShopPackageEntitlement ent = entitlementMapper.selectById(entitlementId);
        if (ent == null || !Objects.equals(ent.getUserId(), userId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "套餐权益不存在或无权使用");
        }
        entitlementStateMachine.validateTransition(ent.getStatus(), EntitlementStatusEnum.RESERVED,
                "当前套餐券状态不可预约（当前状态：" + ent.getStatus() + "）");
        if (ent.getExpireTime() != null && ent.getExpireTime().before(new Date())) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券已过期，无法预约");
        }
        if (StringUtils.isNotBlank(ent.getApplicableStoreIds())) {
            Set<Long> allowed = Arrays.stream(ent.getApplicableStoreIds().split(","))
                    .map(String::trim)
                    .filter(StringUtils::isNotBlank)
                    .map(Long::valueOf)
                    .collect(Collectors.toSet());
            if (!allowed.contains(storeId)) {
                throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券不适用于所选门店");
            }
        }
        return ent;
    }

    private ShopStore requireActiveStore(Long storeId) {
        ShopStore store = storeMapper.selectOne(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getId, storeId)
                .eq(ShopStore::getDelFlag, false)
                .eq(ShopStore::getStatus, 1));
        if (store == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "所选门店不存在或已停业");
        }
        return store;
    }

    private ShopStoreSlot requireBookableSlot(Long slotId, Long storeId) {
        ShopStoreSlot slot = slotMapper.selectById(slotId);
        if (slot == null || !Objects.equals(slot.getStoreId(), storeId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "预约时段不存在或与门店不匹配");
        }
        if (!Objects.equals(slot.getStatus(), 1)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该时段已暂停开放预约");
        }
        LocalDateTime slotStart = LocalDateTime.of(slot.getSlotDate(), slot.getStartTime());
        if (!slotStart.isAfter(LocalDateTime.now())) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该时段已开始或已过期，请选择其他时段");
        }
        return slot;
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }

    private String generateVerifyCode() {
        return "SF" + IdUtil.fastSimpleUUID().substring(0, 10).toUpperCase();
    }

    private ReservationResVO buildReservationResVO(ShopReservation reservation, String goodsName,
                                                   ShopStore store, String modeUsed) {
        ReservationResVO vo = new ReservationResVO();
        vo.setId(reservation.getId());
        vo.setReservationNo(reservation.getReservationNo());
        vo.setEntitlementId(reservation.getEntitlementId());
        vo.setGoodsName(goodsName);
        vo.setStoreId(reservation.getStoreId());
        if (store != null) {
            vo.setStoreName(store.getName());
            vo.setStoreAddress(store.getAddress());
        }
        vo.setSlotId(reservation.getSlotId());
        vo.setSlotDate(reservation.getSlotDate());
        vo.setSlotStartTime(reservation.getSlotStartTime());
        vo.setSlotEndTime(reservation.getSlotEndTime());
        vo.setVerifyCode(reservation.getVerifyCode());
        vo.setStatus(reservation.getStatus());
        ReservationStatusEnum statusEnum = ReservationStatusEnum.fromCode(reservation.getStatus());
        vo.setStatusDesc(statusEnum == null ? reservation.getStatus() : statusEnum.getDesc());
        vo.setSourceType(reservation.getSourceType());
        vo.setModeUsed(modeUsed);
        vo.setCancelTime(reservation.getCancelTime());
        vo.setVerifyTime(reservation.getVerifyTime());
        vo.setCreateTime(reservation.getCreateTime());
        return vo;
    }
}
