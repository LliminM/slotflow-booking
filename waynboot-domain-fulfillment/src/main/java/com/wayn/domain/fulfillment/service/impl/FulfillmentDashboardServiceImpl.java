package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.data.redis.manager.RedisCache;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreSlotMapper;
import com.wayn.domain.api.fulfillment.response.FulfillmentDashboardResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentDashboardService;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 品牌总部履约经营数据看板服务实现。
 * 融合 MySQL 交易履约统计 + Redis HyperLogLog 单日/多日合并去重 UV + Redis ZSet 黄金时段候补热度预警。
 */
@Slf4j
@Service
@AllArgsConstructor
public class FulfillmentDashboardServiceImpl implements IFulfillmentDashboardService {

    private static final double HOT_SLOT_OCCUPANCY_ALERT_THRESHOLD = 85.0;
    private static final int HOT_SLOT_REMAIN_ALERT_THRESHOLD = 2;
    private static final DateTimeFormatter UV_DATE_FORMATTER = DateTimeFormatter.BASIC_ISO_DATE;

    private final ShopStoreMapper storeMapper;
    private final ShopStoreSlotMapper slotMapper;
    private final ShopPackageEntitlementMapper entitlementMapper;
    private final ShopReservationMapper reservationMapper;
    private final RedisCache redisCache;

    @Override
    public FulfillmentDashboardResVO getOverview(int days) {
        int statDays = days <= 0 ? 7 : Math.min(days, 30);
        LocalDate today = LocalDate.now();
        LocalDate futureEnd = today.plusDays(statDays - 1L);

        List<ShopStore> activeStores = storeMapper.selectList(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getDelFlag, false)
                .eq(ShopStore::getStatus, 1));
        Map<Long, ShopStore> storeMap = activeStores.stream()
                .collect(Collectors.toMap(ShopStore::getId, Function.identity(), (a, b) -> a));

        List<ShopPackageEntitlement> allEntitlements = entitlementMapper.selectList(Wrappers.emptyWrapper());
        List<ShopReservation> allReservations = reservationMapper.selectList(Wrappers.emptyWrapper());
        List<ShopStoreSlot> futureSlots = slotMapper.selectList(Wrappers.lambdaQuery(ShopStoreSlot.class)
                .ge(ShopStoreSlot::getSlotDate, today)
                .le(ShopStoreSlot::getSlotDate, futureEnd)
                .eq(ShopStoreSlot::getStatus, 1));

        // 1. 全局权益分布统计
        Map<String, Long> entStatusCount = allEntitlements.stream()
                .collect(Collectors.groupingBy(ShopPackageEntitlement::getStatus, Collectors.counting()));
        long totalIssued = allEntitlements.size();
        long unused = entStatusCount.getOrDefault(EntitlementStatusEnum.UNUSED.getCode(), 0L);
        long waitlisted = entStatusCount.getOrDefault(EntitlementStatusEnum.WAITLISTED.getCode(), 0L);
        long reserved = entStatusCount.getOrDefault(EntitlementStatusEnum.RESERVED.getCode(), 0L);
        long verified = entStatusCount.getOrDefault(EntitlementStatusEnum.VERIFIED.getCode(), 0L);
        long refunded = entStatusCount.getOrDefault(EntitlementStatusEnum.REFUNDED.getCode(), 0L);
        long expired = entStatusCount.getOrDefault(EntitlementStatusEnum.EXPIRED.getCode(), 0L);

        long totalNoShow = allReservations.stream()
                .filter(r -> ReservationStatusEnum.NO_SHOW.getCode().equals(r.getStatus())).count();
        long totalActiveOrDoneRsv = allReservations.stream()
                .filter(r -> !ReservationStatusEnum.CANCELED.getCode().equals(r.getStatus())).count();

        int globalTotalCap = futureSlots.stream().mapToInt(s -> s.getTotalCapacity() == null ? 0 : s.getTotalCapacity()).sum();
        int globalBooked = futureSlots.stream().mapToInt(s -> s.getBookedCount() == null ? 0 : s.getBookedCount()).sum();

        // 2. 分门店维度指标（融合 HyperLogLog 今日 UV 与近 N 日合并去重 UV）
        Map<Long, List<ShopStoreSlot>> slotsByStore = futureSlots.stream()
                .collect(Collectors.groupingBy(ShopStoreSlot::getStoreId));
        Map<Long, List<ShopReservation>> rsvByStore = allReservations.stream()
                .collect(Collectors.groupingBy(ShopReservation::getStoreId));

        List<FulfillmentDashboardResVO.StoreMetricsItem> storeMetrics = new ArrayList<>(activeStores.size());
        for (ShopStore store : activeStores) {
            List<ShopStoreSlot> sList = slotsByStore.getOrDefault(store.getId(), List.of());
            List<ShopReservation> rList = rsvByStore.getOrDefault(store.getId(), List.of());
            int cap = sList.stream().mapToInt(s -> s.getTotalCapacity() == null ? 0 : s.getTotalCapacity()).sum();
            int booked = sList.stream().mapToInt(s -> s.getBookedCount() == null ? 0 : s.getBookedCount()).sum();
            long sVerified = rList.stream().filter(r -> ReservationStatusEnum.VERIFIED.getCode().equals(r.getStatus())).count();
            long sNoShow = rList.stream().filter(r -> ReservationStatusEnum.NO_SHOW.getCode().equals(r.getStatus())).count();
            long sEffective = rList.stream().filter(r -> !ReservationStatusEnum.CANCELED.getCode().equals(r.getStatus())).count();

            FulfillmentDashboardResVO.StoreMetricsItem item = new FulfillmentDashboardResVO.StoreMetricsItem();
            item.setStoreId(store.getId());
            item.setStoreName(store.getName());
            item.setDailyUv(readSingleDayUv(store.getId(), today));
            item.setPeriodUv(readMergedPeriodUv(store.getId(), today, statDays));
            item.setTotalCapacity(cap);
            item.setBookedCount(booked);
            item.setOccupancyRate(percent(booked, cap));
            item.setVerifiedCount(sVerified);
            item.setNoShowCount(sNoShow);
            item.setVerifyRate(percent(sVerified, sEffective));
            item.setNoShowRate(percent(sNoShow, sEffective));
            storeMetrics.add(item);
        }
        storeMetrics.sort(Comparator.comparingLong(FulfillmentDashboardResVO.StoreMetricsItem::getVerifiedCount).reversed());

        // 3. 热门套餐发券与核销排行
        Map<Long, List<ShopPackageEntitlement>> entByGoods = allEntitlements.stream()
                .collect(Collectors.groupingBy(ShopPackageEntitlement::getGoodsId));
        List<FulfillmentDashboardResVO.PackageMetricsItem> topPackages = entByGoods.entrySet().stream()
                .map(entry -> {
                    List<ShopPackageEntitlement> list = entry.getValue();
                    long gIssued = list.size();
                    long gVerified = list.stream()
                            .filter(e -> EntitlementStatusEnum.VERIFIED.getCode().equals(e.getStatus())).count();
                    FulfillmentDashboardResVO.PackageMetricsItem item = new FulfillmentDashboardResVO.PackageMetricsItem();
                    item.setGoodsId(entry.getKey());
                    item.setGoodsName(list.get(0).getGoodsName());
                    item.setIssuedCount(gIssued);
                    item.setVerifiedCount(gVerified);
                    item.setVerifyRate(percent(gVerified, gIssued));
                    return item;
                })
                .sorted(Comparator.comparingLong(FulfillmentDashboardResVO.PackageMetricsItem::getIssuedCount).reversed())
                .limit(10)
                .toList();

        // 4. 黄金时段满载率预警（满载率 >= 85% 或剩余 <= 2，附带 Redis ZSet 候补排队人数）
        List<FulfillmentDashboardResVO.SlotAlertItem> hotSlotAlerts = new ArrayList<>();
        for (ShopStoreSlot slot : futureSlots) {
            int cap = slot.getTotalCapacity() == null ? 0 : slot.getTotalCapacity();
            int booked = slot.getBookedCount() == null ? 0 : slot.getBookedCount();
            int remain = slot.remainCapacity();
            double occ = percent(booked, cap);
            if (cap > 0 && (occ >= HOT_SLOT_OCCUPANCY_ALERT_THRESHOLD || remain <= HOT_SLOT_REMAIN_ALERT_THRESHOLD)) {
                ShopStore store = storeMap.get(slot.getStoreId());
                FulfillmentDashboardResVO.SlotAlertItem alert = new FulfillmentDashboardResVO.SlotAlertItem();
                alert.setSlotId(slot.getId());
                alert.setStoreId(slot.getStoreId());
                alert.setStoreName(store == null ? String.valueOf(slot.getStoreId()) : store.getName());
                alert.setSlotDate(slot.getSlotDate());
                alert.setSlotName(slot.getSlotName());
                alert.setTotalCapacity(cap);
                alert.setBookedCount(booked);
                alert.setRemainCapacity(remain);
                alert.setOccupancyRate(occ);
                alert.setWaitlistCount(readWaitlistSize(slot.getId()));
                hotSlotAlerts.add(alert);
            }
        }
        hotSlotAlerts.sort(Comparator.comparingDouble(FulfillmentDashboardResVO.SlotAlertItem::getOccupancyRate).reversed());

        FulfillmentDashboardResVO vo = new FulfillmentDashboardResVO();
        vo.setStatDays(statDays);
        vo.setActiveStoreCount(activeStores.size());
        vo.setTotalIssuedEntitlements(totalIssued);
        vo.setUnusedCount(unused);
        vo.setWaitlistedCount(waitlisted);
        vo.setReservedCount(reserved);
        vo.setVerifiedCount(verified);
        vo.setRefundedCount(refunded);
        vo.setExpiredCount(expired);
        vo.setOverallVerifyRate(percent(verified, totalIssued));
        vo.setOverallNoShowRate(percent(totalNoShow, totalActiveOrDoneRsv));
        vo.setOverallSlotOccupancyRate(percent(globalBooked, globalTotalCap));
        vo.setStoreMetrics(storeMetrics);
        vo.setTopPackages(topPackages);
        vo.setHotSlotAlerts(hotSlotAlerts);
        return vo;
    }

    private long readSingleDayUv(Long storeId, LocalDate date) {
        try {
            String key = RedisKeyEnum.STORE_DAILY_UV_HLL.getKey(storeId + ":" + date.format(UV_DATE_FORMATTER));
            Long count = redisCache.pfCount(key);
            return count == null ? 0L : count;
        } catch (Exception e) {
            return 0L;
        }
    }

    private long readMergedPeriodUv(Long storeId, LocalDate endDate, int days) {
        try {
            String[] keys = new String[days];
            for (int i = 0; i < days; i++) {
                LocalDate d = endDate.minusDays(i);
                keys[i] = RedisKeyEnum.STORE_DAILY_UV_HLL.getKey(storeId + ":" + d.format(UV_DATE_FORMATTER));
            }
            Long merged = redisCache.pfCount(keys);
            return merged == null ? 0L : merged;
        } catch (Exception e) {
            return 0L;
        }
    }

    private long readWaitlistSize(Long slotId) {
        try {
            Long size = redisCache.zCard(RedisKeyEnum.SLOT_WAITLIST_ZSET.getKey(slotId));
            return size == null ? 0L : size;
        } catch (Exception e) {
            return 0L;
        }
    }

    private double percent(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return BigDecimal.valueOf(numerator * 100.0 / denominator)
                .setScale(2, RoundingMode.HALF_UP)
                .doubleValue();
    }
}
