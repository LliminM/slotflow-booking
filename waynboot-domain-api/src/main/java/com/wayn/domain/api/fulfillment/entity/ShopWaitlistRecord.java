package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;

/**
 * 约满候补排队记录实体。
 */
@Data
@TableName("shop_waitlist_record")
public class ShopWaitlistRecord implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String waitlistNo;

    private Long entitlementId;

    private Long userId;

    private Long storeId;

    private Long slotId;

    private String status;

    private Long joinTimeMillis;

    private Long promotedReservationId;

    private Date createTime;

    private Date updateTime;
}
