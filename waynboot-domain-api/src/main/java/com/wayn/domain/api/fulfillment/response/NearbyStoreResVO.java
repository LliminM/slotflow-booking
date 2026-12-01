package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 附近可预约门店列表项视图（融合 GEO 距离 + Pipeline 聚合动态余位）。
 */
@Data
public class NearbyStoreResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long storeId;

    private String storeCode;

    private String name;

    private String city;

    private String address;

    private String phone;

    private BigDecimal longitude;

    private BigDecimal latitude;

    private String businessHours;

    /**
     * 距离当前位置的公里数（保留2位小数）
     */
    private Double distanceKm;

    private LocalDate targetDate;

    /**
     * 目标日期全部开放时段的剩余可约总名额
     */
    private Integer totalRemainCapacity;

    /**
     * 目标日期仍有余位的时段数量
     */
    private Integer availableSlotCount;

    /**
     * 是否有空位标签
     */
    private Boolean hasAvailableSlot;
}
