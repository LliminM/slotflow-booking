package com.wayn.domain.api.fulfillment.request;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 顾客提交分时段预约请求参数。
 */
@Data
public class ReservationCreateReqVO {

    @NotNull(message = "套餐权益ID不能为空")
    private Long entitlementId;

    @NotNull(message = "门店ID不能为空")
    private Long storeId;

    @NotNull(message = "预约时段ID不能为空")
    private Long slotId;

    /**
     * 并发控制模式（用于压测对比演进）：V1_MYSQL_CAS 或 V2_REDIS_LUA（默认）
     */
    private String mode;
}
