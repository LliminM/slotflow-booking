package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDate;

/**
 * 门店分日分时容量一键放号请求参数。
 */
@Data
public class SlotReleaseReqVO {

    @NotNull(message = "门店ID不能为空")
    private Long storeId;

    @NotNull(message = "开始日期不能为空")
    private LocalDate startDate;

    @NotNull(message = "结束日期不能为空")
    private LocalDate endDate;
}
