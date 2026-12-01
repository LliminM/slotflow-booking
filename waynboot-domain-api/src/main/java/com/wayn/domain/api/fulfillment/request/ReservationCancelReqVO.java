package com.wayn.domain.api.fulfillment.request;

import lombok.Data;

/**
 * 顾客取消预约请求参数。
 */
@Data
public class ReservationCancelReqVO {

    private String reason;
}
