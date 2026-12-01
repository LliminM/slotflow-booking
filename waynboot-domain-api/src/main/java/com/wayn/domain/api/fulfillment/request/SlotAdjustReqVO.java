package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.Min;
import lombok.Data;

/**
 * 单个时段临时调容或开关请求参数。
 */
@Data
public class SlotAdjustReqVO {

    @Min(value = 0, message = "总容量不能为负数")
    private Integer totalCapacity;

    /**
     * 1-开放预约 0-临时关停
     */
    private Integer status;
}
