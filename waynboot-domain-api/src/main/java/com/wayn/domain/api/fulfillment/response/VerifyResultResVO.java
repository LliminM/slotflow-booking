package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;

/**
 * 一次性到店核销结果视图。
 */
@Data
public class VerifyResultResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long flowId;

    private String verifyFlowKey;

    private Long reservationId;

    private String reservationNo;

    private Long entitlementId;

    private Long orderId;

    private String goodsName;

    private Long storeId;

    private String storeName;

    private LocalDate slotDate;

    private LocalTime slotStartTime;

    private LocalTime slotEndTime;

    private Long clerkUserId;

    private Date verifyTime;

    /**
     * 是否已联动将所属订单标记为已完成
     */
    private Boolean orderCompleted;
}
