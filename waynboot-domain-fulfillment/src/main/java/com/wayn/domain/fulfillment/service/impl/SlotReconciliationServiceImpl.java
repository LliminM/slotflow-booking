package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopSlotReconcileLog;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopSlotReconcileLogMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.response.SlotReconcileSummaryResVO;
import com.wayn.domain.api.fulfillment.service.ISlotReconciliationService;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 门店分时名额对账与 Redis 缓存漂移自动修复服务实现。
 *
 * <ul>
 *   <li><b>DB 内部名额对账</b>：以 {@code shop_reservation} 中有效占位记录（{@code RESERVED + VERIFIED}）为账本真值，
 *       核对 {@code shop_store_slot.booked_count}，发现不一致落对账日志并受控修复；</li>
 *   <li><b>Redis 漂移校准</b>：通过 Pipeline 批量拉取未来 N 天时段余量快照，修复极端宕机导致的少扣/多扣漂移。</li>
 * </ul>
 */
@Slf4j
@Service
@AllArgsConstructor
public class SlotReconciliationServiceImpl implements ISlotReconciliationService {

    public static final String DIFF_TYPE_DB_BOOKED = "DB_BOOKED_MISMATCH";
    public static final String DIFF_TYPE_REDIS_REMAIN = "REDIS_REMAIN_DRIFT";

    private final ShopStoreSlotMapper slotMapper;
    private final ShopReservationMapper reservationMapper;
    private final ShopSlotReconcileLogMapper reconcileLogMapper;
    private final RedisCache redisCache;
    private final StoreCacheSyncSupport storeCacheSyncSupport;

    @Override
    public SlotReconcileSummaryResVO reconcileDbBookedCounts(int daysAhead, boolean autoRepair) {
        int safeDays = Math.max(1, Math.min(daysAhead, 31));
        LocalDate start = LocalDate.now();
        LocalDate end = start.plusDays(safeDays - 1L);

        List<ShopStoreSlot> slots = slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .ge(ShopStoreSlot::getSlotDate, start)
                .le(ShopStoreSlot::getSlotDate, end));
        if (CollectionUtils.isEmpty(slots)) {
            return SlotReconcileSummaryResVO.builder()
                    .diffType(DIFF_TYPE_DB_BOOKED)
                    .checkedSlotCount(0).mismatchCount(0).repairedCount(0).build();
        }

        List<Long> slotIds = slots.stream().map(ShopStoreSlot::getId).toList();
        List<ShopReservation> activeReservations = reservationMapper.selectList(Wrappers.lambdaQuery(ShopReservation.class)
                .in(ShopReservation::getSlotId, slotIds)
                .in(ShopReservation::getStatus, List.of(
                        ReservationStatusEnum.RESERVED.getCode(),
                        ReservationStatusEnum.VERIFIED.getCode())));
        Map<Long, Long> actualCountBySlot = activeReservations.stream()
                .collect(Collectors.groupingBy(ShopReservation::getSlotId, Collectors.counting()));

        int mismatchCount = 0;
        int repairedCount = 0;
        Date now = new Date();
        for (ShopStoreSlot slot : slots) {
            int expectedBooked = actualCountBySlot.getOrDefault(slot.getId(), 0L).intValue();
            int actualBooked = slot.getBookedCount() == null ? 0 : slot.getBookedCount();
            if (expectedBooked == actualBooked) {
                continue;
            }
            mismatchCount++;
            boolean repaired = false;
            if (autoRepair) {
                int updated = slotMapper.update(null, Wrappers.lambdaUpdate(ShopStoreSlot.class)
                        .eq(ShopStoreSlot::getId, slot.getId())
                        .set(ShopStoreSlot::getBookedCount, expectedBooked)
                        .set(ShopStoreSlot::getUpdateTime, now));
                if (updated == 1) {
                    slot.setBookedCount(expectedBooked);
                    storeCacheSyncSupport.syncSlotRemainCounter(slot);
                    repaired = true;
                    repairedCount++;
                }
            }
            recordReconcileLog(slot, DIFF_TYPE_DB_BOOKED, expectedBooked, actualBooked, repaired,
                    "DB booked_count(" + actualBooked + ") != 有效预约单汇总(" + expectedBooked + ")");
        }

        log.info("slot_db_reconcile_done checked={} mismatch={} repaired={} autoRepair={}",
                slots.size(), mismatchCount, repairedCount, autoRepair);
        return SlotReconcileSummaryResVO.builder()
                .diffType(DIFF_TYPE_DB_BOOKED)
                .checkedSlotCount(slots.size())
                .mismatchCount(mismatchCount)
                .repairedCount(repairedCount)
                .build();
    }

    @Override
    public SlotReconcileSummaryResVO calibrateRedisSlotRemains(int daysAhead, boolean autoRepair) {
        int safeDays = Math.max(1, Math.min(daysAhead, 31));
        LocalDate start = LocalDate.now();
        LocalDate end = start.plusDays(safeDays - 1L);

        List<ShopStoreSlot> slots = slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .ge(ShopStoreSlot::getSlotDate, start)
                .le(ShopStoreSlot::getSlotDate, end));
        if (CollectionUtils.isEmpty(slots)) {
            return SlotReconcileSummaryResVO.builder()
                    .diffType(DIFF_TYPE_REDIS_REMAIN)
                    .checkedSlotCount(0).mismatchCount(0).repairedCount(0).build();
        }

        List<String> keys = slots.stream()
                .map(slot -> RedisKeyEnum.SLOT_REMAIN_COUNTER.getKey(slot.getId()))
                .toList();
        List<Object> redisValues = redisCache.pipelineGetObjects(keys);

        int mismatchCount = 0;
        int repairedCount = 0;
        for (int i = 0; i < slots.size(); i++) {
            ShopStoreSlot slot = slots.get(i);
            int expectedRemain = Objects.equals(slot.getStatus(), 1) ? slot.remainCapacity() : 0;
            Object raw = (redisValues != null && i < redisValues.size()) ? redisValues.get(i) : null;
            Integer actualRedisRemain = parseIntSafely(raw);

            if (actualRedisRemain != null && actualRedisRemain == expectedRemain) {
                continue;
            }
            mismatchCount++;
            boolean repaired = false;
            if (autoRepair) {
                storeCacheSyncSupport.syncSlotRemainCounter(slot);
                repaired = true;
                repairedCount++;
            }
            recordReconcileLog(slot, DIFF_TYPE_REDIS_REMAIN, expectedRemain,
                    actualRedisRemain == null ? -1 : actualRedisRemain, repaired,
                    "Redis remain(" + actualRedisRemain + ") != MySQL 期望剩余名额(" + expectedRemain + ")");
        }

        log.info("slot_redis_calibrate_done checked={} mismatch={} repaired={} autoRepair={}",
                slots.size(), mismatchCount, repairedCount, autoRepair);
        return SlotReconcileSummaryResVO.builder()
                .diffType(DIFF_TYPE_REDIS_REMAIN)
                .checkedSlotCount(slots.size())
                .mismatchCount(mismatchCount)
                .repairedCount(repairedCount)
                .build();
    }

    @Override
    public IPage<ShopSlotReconcileLog> listReconcileLogs(Page<ShopSlotReconcileLog> page, String diffType, Boolean repaired) {
        return reconcileLogMapper.selectPage(page, Wrappers.lambdaQuery(ShopSlotReconcileLog.class)
                .eq(StringUtils.isNotBlank(diffType), ShopSlotReconcileLog::getDiffType, diffType)
                .eq(repaired != null, ShopSlotReconcileLog::getRepaired, repaired)
                .orderByDesc(ShopSlotReconcileLog::getCreateTime));
    }

    private void recordReconcileLog(ShopStoreSlot slot, String diffType, int expected, int actual,
                                    boolean repaired, String detail) {
        ShopSlotReconcileLog logEntry = new ShopSlotReconcileLog();
        logEntry.setStoreId(slot.getStoreId());
        logEntry.setSlotId(slot.getId());
        logEntry.setSlotDate(slot.getSlotDate());
        logEntry.setDiffType(diffType);
        logEntry.setExpectedValue(expected);
        logEntry.setActualValue(actual);
        logEntry.setRepaired(repaired);
        logEntry.setDetail(detail);
        logEntry.setCreateTime(new Date());
        reconcileLogMapper.insert(logEntry);
    }

    private Integer parseIntSafely(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.valueOf(String.valueOf(raw).replace("\"", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
