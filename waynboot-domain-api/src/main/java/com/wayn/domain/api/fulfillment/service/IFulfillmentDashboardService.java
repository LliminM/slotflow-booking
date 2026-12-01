package com.wayn.domain.api.fulfillment.service;

import com.wayn.domain.api.fulfillment.response.FulfillmentDashboardResVO;

/**
 * 品牌总部履约经营数据看板服务接口。
 */
public interface IFulfillmentDashboardService {

    /**
     * 聚合门店访问热度（HyperLogLog UV）、预约率、核销率、爽约率、热门套餐排行及黄金时段满载预警。
     *
     * @param days 统计天数（默认 7 天）
     * @return 看板聚合结果
     */
    FulfillmentDashboardResVO getOverview(int days);
}
