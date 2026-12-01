package com.wayn.domain.api.fulfillment.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/**
 * 门店分时容量批量放号结果。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SlotReleaseResVO {

    private Long storeId;

    private LocalDate startDate;

    private LocalDate endDate;

    private int createdCount;

    private int skippedCount;
}
