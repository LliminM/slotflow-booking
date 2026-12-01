package com.wayn.admin.api.controller.fulfillment;

import com.wayn.domain.api.fulfillment.response.FulfillmentDashboardResVO;
import com.wayn.domain.api.fulfillment.service.IFulfillmentDashboardService;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 总部后台 - 履约经营数据看板接口（HyperLogLog UV、核销率、爽约率、热门套餐、黄金时段满载与候补预警）。
 */
@RestController
@AllArgsConstructor
@RequestMapping("shop/fulfillment/dashboard")
public class AdminFulfillmentDashboardController {

    private final IFulfillmentDashboardService dashboardService;

    @PreAuthorize("@ss.hasPermi('shop:fulfillment:dashboard')")
    @GetMapping("overview")
    public R<FulfillmentDashboardResVO> overview(@RequestParam(defaultValue = "7") Integer days) {
        return R.success(dashboardService.getOverview(days == null ? 7 : days));
    }
}
