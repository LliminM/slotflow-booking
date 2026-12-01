package com.wayn.domain.api.fulfillment.request;

import lombok.Data;

import java.time.LocalDate;

/**
 * 附近有空位门店检索请求参数。
 */
@Data
public class NearbyStoreQueryReqVO {

    private Double longitude;

    private Double latitude;

    /**
     * 搜索半径（公里），默认 10km
     */
    private Double radiusKm = 10.0;

    /**
     * 目标预约日期，默认当天
     */
    private LocalDate date;

    /**
     * 可选：按某张套餐券的适用门店范围过滤
     */
    private Long entitlementId;

    /**
     * 是否仅展示目标日期仍有空位的门店
     */
    private Boolean onlyAvailable = false;

    private Integer pageNum = 1;

    private Integer pageSize = 10;
}
