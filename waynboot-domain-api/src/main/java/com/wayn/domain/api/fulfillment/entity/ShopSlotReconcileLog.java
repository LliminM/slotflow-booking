package com.wayn.domain.api.fulfillment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.Date;

/**
 * 门店分时名额与缓存对账异常日志实体。
 */
@Data
@TableName("shop_slot_reconcile_log")
public class ShopSlotReconcileLog implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;

    private Long slotId;

    private LocalDate slotDate;

    private String diffType;

    private Integer expectedValue;

    private Integer actualValue;

    private Boolean repaired;

    private String detail;

    private Date createTime;
}
