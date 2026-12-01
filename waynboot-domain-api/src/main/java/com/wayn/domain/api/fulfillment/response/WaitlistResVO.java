package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;

/**
 * 约满候补排队视图（含 Redis ZSet 实时排队位次）。
 */
@Data
public class WaitlistResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;

    private String waitlistNo;

    private Long entitlementId;

    private String goodsName;

    private Long storeId;

    private String storeName;

    private Long slotId;

    private LocalDate slotDate;

    private LocalTime slotStartTime;

    private LocalTime slotEndTime;

    private String status;

    /**
     * 当前排队位次（从 1 开始；非排队状态为 null）
     */
    private Long rankPosition;

    /**
     * 当前时段候补队列总人数
     */
    private Long totalWaiting;

    private Long promotedReservationId;

    private Date createTime;
}
