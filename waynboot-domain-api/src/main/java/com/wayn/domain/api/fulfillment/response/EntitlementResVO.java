package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;

/**
 * 顾客套餐卡包权益详情视图（附带当前有效预约与核销码信息）。
 */
@Data
public class EntitlementResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;

    private String entitlementNo;

    private Long orderId;

    private String orderSn;

    private Long goodsId;

    private String goodsName;

    private String applicableStoreIds;

    private Integer cancelDeadlineMinutes;

    private Integer noShowGraceMinutes;

    private String status;

    private String statusDesc;

    private Date expireTime;

    private Date createTime;

    /**
     * 关联当前有效预约单信息（已预约或已核销时有值）
     */
    private Long activeReservationId;

    private String reservationNo;

    private Long storeId;

    private String storeName;

    private LocalDate slotDate;

    private LocalTime slotStartTime;

    private LocalTime slotEndTime;

    private String verifyCode;

    private String reservationStatus;
}
