package com.wayn.domain.fulfillment.support;

import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * 门店分时静态结构缓存项（不含实时 bookedCount，专门用于动静分离缓存）。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class StoreSlotStaticCacheItem implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private Long slotId;

    private Long storeId;

    private LocalDate slotDate;

    private String slotCode;

    private String slotName;

    private LocalTime startTime;

    private LocalTime endTime;

    private Integer totalCapacity;

    private Integer status;

    public static StoreSlotStaticCacheItem fromEntity(ShopStoreSlot slot) {
        return new StoreSlotStaticCacheItem(
                slot.getId(),
                slot.getStoreId(),
                slot.getSlotDate(),
                slot.getSlotCode(),
                slot.getSlotName(),
                slot.getStartTime(),
                slot.getEndTime(),
                slot.getTotalCapacity(),
                slot.getStatus()
        );
    }
}
