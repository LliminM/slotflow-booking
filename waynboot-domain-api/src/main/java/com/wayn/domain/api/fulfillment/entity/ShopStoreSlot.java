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
 * 门店分日分时接待容量池实体。
 */
@Data
@TableName("shop_store_slot")
public class ShopStoreSlot implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long storeId;

    private LocalDate slotDate;

    private String slotCode;

    private String slotName;

    private LocalTime startTime;

    private LocalTime endTime;

    private Integer totalCapacity;

    private Integer bookedCount;

    /**
     * 1-开放预约 0-已关停
     */
    private Integer status;

    private Date createTime;

    private Date updateTime;

    public int remainCapacity() {
        int total = totalCapacity == null ? 0 : totalCapacity;
        int booked = bookedCount == null ? 0 : bookedCount;
        return Math.max(0, total - booked);
    }
}
