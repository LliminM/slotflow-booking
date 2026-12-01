package com.wayn.domain.api.fulfillment.response;

import com.wayn.domain.api.fulfillment.entity.ShopStore;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.List;

/**
 * 门店分时预约详情聚合视图（门店静态档案 + 当日 HyperLogLog UV + 动静分离合并后的时段余量列表）。
 */
@Data
public class StoreSlotsDetailResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private ShopStore store;

    private LocalDate slotDate;

    private Long dailyUv;

    private List<StoreSlotItemResVO> slots;
}
