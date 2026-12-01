package com.wayn.domain.api.fulfillment.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 门店分时名额与 Redis 缓存漂移对账汇总视图。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SlotReconcileSummaryResVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String diffType;

    private int checkedSlotCount;

    private int mismatchCount;

    private int repairedCount;
}
