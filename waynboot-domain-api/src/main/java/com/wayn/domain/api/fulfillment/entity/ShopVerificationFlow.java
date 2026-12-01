package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;

/**
 * 门店一次性到店核销幂等流水实体。
 */
@Data
@TableName("shop_verification_flow")
public class ShopVerificationFlow implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String verifyFlowKey;

    private Long reservationId;

    private Long entitlementId;

    private Long orderId;

    private Long storeId;

    private Long clerkUserId;

    private String verifyCode;

    private Date verifyTime;

    private String remark;
}
