package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.Date;

/**
 * 顾客到店套餐权益券实体。
 */
@Data
@TableName("shop_package_entitlement")
public class ShopPackageEntitlement implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String entitlementNo;

    private Long orderId;

    private String orderSn;

    private Long orderGoodsId;

    private Integer itemSeq;

    private Long userId;

    private Long goodsId;

    private String goodsName;

    private String applicableStoreIds;

    private Integer cancelDeadlineMinutes;

    private Integer noShowGraceMinutes;

    private String status;

    private Date expireTime;

    private Integer version;

    private Date createTime;

    private Date updateTime;
}
