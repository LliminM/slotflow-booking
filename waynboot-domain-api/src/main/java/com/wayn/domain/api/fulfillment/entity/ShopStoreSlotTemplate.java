package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalTime;
import java.util.Date;

/**
 * 门店日常时段模板实体。
 */
@Data
@TableName("shop_store_slot_template")
public class ShopStoreSlotTemplate implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;

    private String slotCode;

    private String slotName;

    private LocalTime startTime;

    private LocalTime endTime;

    /**
     * 0-全周通用 1-工作日 2-周末节假日
     */
    private Integer dayType;

    private Integer defaultCapacity;

    private Integer status;

    private Date createTime;

    private Date updateTime;
}
