package com.wayn.domain.api.fulfillment.response;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;

/**
 * 顾客预约单详情视图。
 */
@Data
public class ReservationResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long id;

    private String reservationNo;

    private Long entitlementId;

    private String goodsName;

    private Long storeId;

    private String storeName;

    private String storeAddress;

    private Long slotId;

    private LocalDate slotDate;

    private LocalTime slotStartTime;

    private LocalTime slotEndTime;

    private String verifyCode;

    private String status;

    private String statusDesc;

    private String sourceType;

    /**
     * 实际执行的并发控制路径（V1_MYSQL_CAS / V2_REDIS_LUA / V2_FALLBACK_MYSQL）
     */
    private String modeUsed;

    private Date cancelTime;

    private Date verifyTime;

    private Date createTime;
}
