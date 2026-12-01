package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;

/**
 * 品牌总部 - 履约经营数据看板聚合视图。
 */
@Data
public class FulfillmentDashboardResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private int statDays;

    private int activeStoreCount;

    private long totalIssuedEntitlements;

    private long unusedCount;

    private long waitlistedCount;

    private long reservedCount;

    private long verifiedCount;

    private long refundedCount;

    private long expiredCount;

    /**
     * 整体核销率（百分比，如 68.5）
     */
    private double overallVerifyRate;

    /**
     * 整体爽约率（百分比）
     */
    private double overallNoShowRate;

    /**
     * 未来 N 天门店时段平均满载率（百分比）
     */
    private double overallSlotOccupancyRate;

    private List<StoreMetricsItem> storeMetrics;

    private List<PackageMetricsItem> topPackages;

    private List<SlotAlertItem> hotSlotAlerts;

    @Data
    public static class StoreMetricsItem implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private Long storeId;
        private String storeName;
        /** 今日 HyperLogLog 独立访客 UV */
        private long dailyUv;
        /** 近 N 日 HyperLogLog 合并去重 UV */
        private long periodUv;
        private int totalCapacity;
        private int bookedCount;
        private double occupancyRate;
        private long verifiedCount;
        private long noShowCount;
        private double verifyRate;
        private double noShowRate;
    }

    @Data
    public static class PackageMetricsItem implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private Long goodsId;
        private String goodsName;
        private long issuedCount;
        private long verifiedCount;
        private double verifyRate;
    }

    @Data
    public static class SlotAlertItem implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;

        private Long slotId;
        private Long storeId;
        private String storeName;
        private LocalDate slotDate;
        private String slotName;
        private int totalCapacity;
        private int bookedCount;
        private int remainCapacity;
        private double occupancyRate;
        /** 当前 Redis ZSet 候补排队人数 */
        private long waitlistCount;
    }
}
