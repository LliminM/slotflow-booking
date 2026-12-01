package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * 门店单个分时余量视图（静态时段结构 + 动态剩余名额聚合结果）。
 */
@Data
public class StoreSlotItemResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long slotId;

    private Long storeId;

    private LocalDate slotDate;

    private String slotCode;

    private String slotName;

    private LocalTime startTime;

    private LocalTime endTime;

    private Integer totalCapacity;

    private Integer remainCapacity;

    /**
     * 1-开放预约 0-已关停
     */
    private Integer status;

    /**
     * 是否可直接预约
     */
    private Boolean bookable;

    /**
     * 是否允许加入约满候补（开放且余量=0且未过开场时间）
     */
    private Boolean waitlistAllowed;
}
