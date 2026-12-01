package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Date;

/**
 * 顾客门店分时预约单实体。
 */
@Data
@TableName("shop_reservation")
public class ShopReservation implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String reservationNo;

    private Long entitlementId;

    private Long userId;

    private Long storeId;

    private Long slotId;

    private LocalDate slotDate;

    private LocalTime slotStartTime;

    private LocalTime slotEndTime;

    private String verifyCode;

    private String status;

    private String sourceType;

    private String cancelReason;

    private Date cancelTime;

    private Date verifyTime;

    private Date createTime;

    private Date updateTime;
}
