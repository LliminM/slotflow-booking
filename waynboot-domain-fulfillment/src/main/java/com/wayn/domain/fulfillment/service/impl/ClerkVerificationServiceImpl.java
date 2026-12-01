package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.data.redis.manager.RedisLock;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopVerificationFlow;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopVerificationFlowMapper;
import com.wayn.domain.api.fulfillment.request.VerifyCodeReqVO;
import com.wayn.domain.api.fulfillment.response.ClerkTodayBoardResVO;
import com.wayn.domain.api.fulfillment.response.VerifyResultResVO;
import com.wayn.domain.api.fulfillment.service.IClerkVerificationService;
import com.wayn.domain.api.trade.entity.Order;
import com.wayn.domain.api.trade.mapper.OrderMapper;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.domain.fulfillment.statemachine.ReservationStateMachine;
import com.wayn.util.enums.OrderStatusEnum;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 门店店员核销与当日排桌看板服务实现。
 * 核销链路严格执行：1) 门店隔离防跨店；2) 有效时间窗校验；3) 权益级分布式锁外置 + 双状态机 CAS；
 * 4) 唯一核销流水键 {@code VERIFY:{reservationId}} 兜底防并发重复核销；5) BitMap 记录月度到店打卡。
 */
@Slf4j
@Service
public class ClerkVerificationServiceImpl implements IClerkVerificationService {

    private static final int EARLY_CHECKIN_MINUTES = 30;
    private static final String VERIFY_FLOW_PREFIX = "VERIFY:";
    private static final DateTimeFormatter YM_FORMATTER = DateTimeFormatter.ofPattern("yyyyMM");

    private final ShopReservationMapper reservationMapper;
    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopVerificationFlowMapper verificationFlowMapper;
    private final ShopStoreMapper storeMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final OrderMapper orderMapper;
    private final ReservationStateMachine reservationStateMachine;
    private final EntitlementStateMachine entitlementStateMachine;
    private final RedisLock redisLock;
    private final RedisCache redisCache;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public ClerkVerificationServiceImpl(ShopReservationMapper reservationMapper,
                                        ShopPackageEntitlementMapper entitlementMapper,
                                        ShopVerificationFlowMapper verificationFlowMapper,
                                        ShopStoreMapper storeMapper,
                                        ShopStoreSlotMapper slotMapper,
                                        OrderMapper orderMapper,
                                        ReservationStateMachine reservationStateMachine,
                                        EntitlementStateMachine entitlementStateMachine,
                                        RedisLock redisLock,
                                        RedisCache redisCache,
                                        PlatformTransactionManager transactionManager) {
        this(reservationMapper, entitlementMapper, verificationFlowMapper, storeMapper, slotMapper,
                orderMapper, reservationStateMachine, entitlementStateMachine, redisLock, redisCache,
                transactionManager == null ? null : new TransactionTemplate(transactionManager));
    }

    ClerkVerificationServiceImpl(ShopReservationMapper reservationMapper,
                                 ShopPackageEntitlementMapper entitlementMapper,
                                 ShopVerificationFlowMapper verificationFlowMapper,
                                 ShopStoreMapper storeMapper,
                                 ShopStoreSlotMapper slotMapper,
                                 OrderMapper orderMapper,
                                 ReservationStateMachine reservationStateMachine,
                                 EntitlementStateMachine entitlementStateMachine,
                                 RedisLock redisLock,
                                 RedisCache redisCache,
                                 TransactionTemplate transactionTemplate) {
        this.reservationMapper = reservationMapper;
        this.entitlementMapper = entitlementMapper;
        this.verificationFlowMapper = verificationFlowMapper;
        this.storeMapper = storeMapper;
        this.slotMapper = slotMapper;
        this.orderMapper = orderMapper;
        this.reservationStateMachine = reservationStateMachine;
        this.entitlementStateMachine = entitlementStateMachine;
        this.redisLock = redisLock;
        this.redisCache = redisCache;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public VerifyResultResVO verifyByCode(Long clerkUserId, Long clerkBoundStoreId, VerifyCodeReqVO reqVO) {
        if (clerkUserId == null || reqVO == null || StringUtils.isBlank(reqVO.getVerifyCode())) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "核销码不能为空");
        }
        String normalizedCode = reqVO.getVerifyCode().trim().toUpperCase();
        ShopReservation snapshot = reservationMapper.selectOne(Wrappers.lambdaQuery(ShopReservation.class)
                .eq(ShopReservation::getVerifyCode, normalizedCode)
                .last("limit 1"));
        if (snapshot == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "核销码无效或预约记录不存在");
        }

        // 1. 严格门店防错校验：绑定门店的店员严禁跨店核销
        Long effectiveStoreId = clerkBoundStoreId != null ? clerkBoundStoreId : reqVO.getStoreId();
        if (effectiveStoreId == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "当前账号未绑定门店，请指定核销门店");
        }
        if (!Objects.equals(effectiveStoreId, snapshot.getStoreId())) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "非本门店预约，禁止跨店核销");
        }

        ShopPackageEntitlement entSnapshot = entitlementMapper.selectById(snapshot.getEntitlementId());
        if (entSnapshot == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "关联套餐权益不存在");
        }
        // 2. 有效预约时间窗校验（开场前 30 分钟 ~ 结束时间 + 宽限时间）
        validateVerificationWindow(snapshot, entSnapshot);

        // 3. 权益级分布式锁外置（与取消、退款互斥）
        String lockKey = RedisKeyEnum.ENTITLEMENT_LOCK.getKey(snapshot.getEntitlementId());
        boolean locked = redisLock.tryLock(lockKey, 2000, 0, TimeUnit.MILLISECONDS);
        if (!locked) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该核销码正在被其他终端处理，请勿重复扫码");
        }

        VerifyResultResVO result;
        try {
            result = executeInTransaction(() -> doVerifyInTx(snapshot.getId(), clerkUserId, reqVO.getRemark()));
        } finally {
            redisLock.unLock(lockKey);
        }

        // 4. 核销成功后使用 Redis BitMap 记录用户当月到店打卡
        recordMonthlyCheckinBitmap(snapshot.getUserId());
        return result;
    }

    @Override
    public ClerkTodayBoardResVO getStoreBoard(Long storeId, LocalDate date) {
        LocalDate targetDate = date == null ? LocalDate.now() : date;
        ShopStore store = storeMapper.selectById(storeId);
        if (store == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "门店不存在");
        }
        List<ShopStoreSlot> slots = slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .eq(ShopStoreSlot::getStoreId, storeId)
                .eq(ShopStoreSlot::getSlotDate, targetDate)
                .orderByAsc(ShopStoreSlot::getStartTime));

        List<ShopReservation> dayReservations = reservationMapper.selectList(Wrappers.lambdaQuery(ShopReservation.class)
                .eq(ShopReservation::getStoreId, storeId)
                .eq(ShopReservation::getSlotDate, targetDate));

        Map<Long, List<ShopReservation>> bySlot = dayReservations.stream()
                .collect(Collectors.groupingBy(ShopReservation::getSlotId));

        int totalCap = 0;
        int totalBooked = 0;
        int totalVerified = 0;
        int totalPending = 0;
        int totalNoShow = 0;

        List<ClerkTodayBoardResVO.SlotBoardItem> items = new ArrayList<>(slots.size());
        for (ShopStoreSlot slot : slots) {
            List<ShopReservation> list = bySlot.getOrDefault(slot.getId(), List.of());
            int verified = (int) list.stream().filter(r -> ReservationStatusEnum.VERIFIED.getCode().equals(r.getStatus())).count();
            int pending = (int) list.stream().filter(r -> ReservationStatusEnum.RESERVED.getCode().equals(r.getStatus())).count();
            int noShow = (int) list.stream().filter(r -> ReservationStatusEnum.NO_SHOW.getCode().equals(r.getStatus())).count();
            int cap = slot.getTotalCapacity() == null ? 0 : slot.getTotalCapacity();
            int booked = slot.getBookedCount() == null ? 0 : slot.getBookedCount();

            ClerkTodayBoardResVO.SlotBoardItem item = new ClerkTodayBoardResVO.SlotBoardItem();
            item.setSlotId(slot.getId());
            item.setSlotName(slot.getSlotName());
            item.setStartTime(slot.getStartTime());
            item.setEndTime(slot.getEndTime());
            item.setTotalCapacity(cap);
            item.setBookedCount(booked);
            item.setVerifiedCount(verified);
            item.setPendingCount(pending);
            item.setNoShowCount(noShow);
            items.add(item);

            totalCap += cap;
            totalBooked += booked;
            totalVerified += verified;
            totalPending += pending;
            totalNoShow += noShow;
        }

        ClerkTodayBoardResVO board = new ClerkTodayBoardResVO();
        board.setStoreId(storeId);
        board.setStoreName(store.getName());
        board.setDate(targetDate);
        board.setTotalCapacity(totalCap);
        board.setBookedCount(totalBooked);
        board.setVerifiedCount(totalVerified);
        board.setPendingCount(totalPending);
        board.setNoShowCount(totalNoShow);
        board.setSlots(items);
        return board;
    }

    @Override
    public IPage<ShopVerificationFlow> listVerificationFlows(Page<ShopVerificationFlow> page, Long storeId, LocalDate date) {
        Date dayStart = null;
        Date dayEnd = null;
        if (date != null) {
            dayStart = Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant());
            dayEnd = Date.from(date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant());
        }
        return verificationFlowMapper.selectPage(page, Wrappers.lambdaQuery(ShopVerificationFlow.class)
                .eq(storeId != null, ShopVerificationFlow::getStoreId, storeId)
                .ge(dayStart != null, ShopVerificationFlow::getVerifyTime, dayStart)
                .lt(dayEnd != null, ShopVerificationFlow::getVerifyTime, dayEnd)
                .orderByDesc(ShopVerificationFlow::getVerifyTime));
    }

    @Override
    public long getUserMonthlyCheckinDays(Long userId, String yearMonth) {
        if (userId == null) {
            return 0L;
        }
        String ym = StringUtils.isNotBlank(yearMonth) ? yearMonth : YearMonth.now().format(YM_FORMATTER);
        String key = RedisKeyEnum.USER_MONTHLY_CHECKIN_BITMAP.getKey(userId + ":" + ym);
        Long count = redisCache.bitCount(key);
        return count == null ? 0L : count;
    }

    private VerifyResultResVO doVerifyInTx(Long reservationId, Long clerkUserId, String remark) {
        ShopReservation reservation = reservationMapper.selectById(reservationId);
        if (reservation == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "预约单不存在");
        }
        reservationStateMachine.validateTransition(reservation.getStatus(), ReservationStatusEnum.VERIFIED,
                "该预约单当前状态不可核销（当前状态：" + reservation.getStatus() + "）");

        ShopPackageEntitlement entitlement = entitlementMapper.selectById(reservation.getEntitlementId());
        if (entitlement == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "关联套餐权益不存在");
        }
        if (EntitlementStatusEnum.REFUNDING.getCode().equals(entitlement.getStatus())
                || EntitlementStatusEnum.REFUNDED.getCode().equals(entitlement.getStatus())) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该套餐券已申请退款或已退款，禁止核销");
        }
        entitlementStateMachine.validateTransition(entitlement.getStatus(), EntitlementStatusEnum.VERIFIED,
                "该套餐券当前状态不可核销（当前状态：" + entitlement.getStatus() + "）");

        Date now = new Date();
        // CAS 1: 预约单 RESERVED -> VERIFIED
        LambdaUpdateWrapper<ShopReservation> rsvWrapper = Wrappers.lambdaUpdate(ShopReservation.class)
                .eq(ShopReservation::getId, reservationId)
                .set(ShopReservation::getStatus, ReservationStatusEnum.VERIFIED.getCode())
                .set(ShopReservation::getVerifyTime, now)
                .set(ShopReservation::getUpdateTime, now);
        reservationStateMachine.applyExpectedStatus(rsvWrapper, ReservationStatusEnum.RESERVED);
        if (reservationMapper.update(null, rsvWrapper) != 1) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "核销失败：预约单已被核销或已取消");
        }

        // CAS 2: 套餐权益 RESERVED -> VERIFIED（防与退款并发冲突）
        LambdaUpdateWrapper<ShopPackageEntitlement> entWrapper = Wrappers.lambdaUpdate(ShopPackageEntitlement.class)
                .eq(ShopPackageEntitlement::getId, entitlement.getId())
                .set(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.VERIFIED.getCode())
                .set(ShopPackageEntitlement::getUpdateTime, now);
        entitlementStateMachine.applyExpectedStatus(entWrapper, EntitlementStatusEnum.RESERVED);
        if (entitlementMapper.update(null, entWrapper) != 1) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "核销失败：套餐权益状态已变更");
        }

        // 唯一核销流水键兜底防重复核销
        ShopVerificationFlow flow = new ShopVerificationFlow();
        flow.setVerifyFlowKey(VERIFY_FLOW_PREFIX + reservationId);
        flow.setReservationId(reservationId);
        flow.setEntitlementId(entitlement.getId());
        flow.setOrderId(entitlement.getOrderId());
        flow.setStoreId(reservation.getStoreId());
        flow.setClerkUserId(clerkUserId);
        flow.setVerifyCode(reservation.getVerifyCode());
        flow.setVerifyTime(now);
        flow.setRemark(StringUtils.defaultString(remark));
        try {
            verificationFlowMapper.insert(flow);
        } catch (DuplicateKeyException e) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "该核销码已完成核销，请勿重复扫码");
        }

        // 若同一订单下所有套餐券均已核销，联动将订单状态更新为已完成（解锁评价闭环）
        boolean orderCompleted = tryCompleteOrderWhenAllVerified(entitlement.getOrderId(), now);

        ShopStore store = storeMapper.selectById(reservation.getStoreId());
        VerifyResultResVO res = new VerifyResultResVO();
        res.setFlowId(flow.getId());
        res.setVerifyFlowKey(flow.getVerifyFlowKey());
        res.setReservationId(reservation.getId());
        res.setReservationNo(reservation.getReservationNo());
        res.setEntitlementId(entitlement.getId());
        res.setOrderId(entitlement.getOrderId());
        res.setGoodsName(entitlement.getGoodsName());
        res.setStoreId(reservation.getStoreId());
        res.setStoreName(store == null ? null : store.getName());
        res.setSlotDate(reservation.getSlotDate());
        res.setSlotStartTime(reservation.getSlotStartTime());
        res.setSlotEndTime(reservation.getSlotEndTime());
        res.setClerkUserId(clerkUserId);
        res.setVerifyTime(now);
        res.setOrderCompleted(orderCompleted);
        return res;
    }

    private boolean tryCompleteOrderWhenAllVerified(Long orderId, Date now) {
        if (orderId == null) {
            return false;
        }
        Long remainingUnverified = entitlementMapper.selectCount(Wrappers.lambdaQuery(ShopPackageEntitlement.class)
                .eq(ShopPackageEntitlement::getOrderId, orderId)
                .ne(ShopPackageEntitlement::getStatus, EntitlementStatusEnum.VERIFIED.getCode()));
        if (remainingUnverified != null && remainingUnverified > 0) {
            return false;
        }
        int updated = orderMapper.update(null, Wrappers.lambdaUpdate(Order.class)
                .eq(Order::getId, orderId)
                .eq(Order::getOrderStatus, OrderStatusEnum.STATUS_PAY.getStatus())
                .set(Order::getOrderStatus, OrderStatusEnum.STATUS_CONFIRM.getStatus())
                .set(Order::getConfirmTime, LocalDateTime.now())
                .set(Order::getUpdateTime, now));
        return updated == 1;
    }

    private void validateVerificationWindow(ShopReservation reservation, ShopPackageEntitlement entitlement) {
        int graceMinutes = entitlement.getNoShowGraceMinutes() == null ? 30 : entitlement.getNoShowGraceMinutes();
        LocalDateTime earliest = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotStartTime())
                .minusMinutes(EARLY_CHECKIN_MINUTES);
        LocalDateTime latest = LocalDateTime.of(reservation.getSlotDate(), reservation.getSlotEndTime())
                .plusMinutes(graceMinutes);
        LocalDateTime now = LocalDateTime.now();
        if (now.isBefore(earliest)) {
            throw new BusinessException(ReturnCodeEnum.ERROR,
                    "未到可核销时间（最早可于开场前 " + EARLY_CHECKIN_MINUTES + " 分钟核销）");
        }
        if (now.isAfter(latest)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "已超过该预约时段的有效核销截止时间");
        }
    }

    private void recordMonthlyCheckinBitmap(Long userId) {
        if (userId == null) {
            return;
        }
        try {
            LocalDate today = LocalDate.now();
            String key = RedisKeyEnum.USER_MONTHLY_CHECKIN_BITMAP.getKey(userId + ":" + today.format(YM_FORMATTER));
            redisCache.setBit(key, today.getDayOfMonth() - 1L, true);
            redisCache.expire(key, RedisKeyEnum.USER_MONTHLY_CHECKIN_BITMAP.getExpireSecond());
        } catch (Exception e) {
            log.warn("记录用户月度到店核销 BitMap 打卡失败（不影响核销主流程）, userId={}", userId, e);
        }
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate == null) {
            return action.get();
        }
        return transactionTemplate.execute(status -> action.get());
    }
}
