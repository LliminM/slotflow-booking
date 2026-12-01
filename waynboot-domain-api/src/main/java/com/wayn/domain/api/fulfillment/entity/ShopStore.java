package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Date;

/**
 * 连锁门店基础档案实体。
 */
@Data
@TableName("shop_store")
public class ShopStore implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String storeCode;

    private String name;

    private String city;

    private String address;

    private String phone;

    private BigDecimal longitude;

    private BigDecimal latitude;

    private String businessHours;

    /**
     * 1-营业中 0-停用
     */
    private Integer status;

    private Boolean delFlag;

    private Date createTime;

    private Date updateTime;
}
