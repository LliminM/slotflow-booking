package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 约满加入候补排队请求参数。
 */
@Data
public class WaitlistJoinReqVO {

    @NotNull(message = "套餐权益ID不能为空")
    private Long entitlementId;

    @NotNull(message = "门店ID不能为空")
    private Long storeId;

    @NotNull(message = "时段ID不能为空")
    private Long slotId;
}
