package com.wayn.mobile.api.controller.fulfillment;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.common.base.controller.BaseController;
import com.wayn.domain.api.fulfillment.response.EntitlementResVO;
import com.wayn.domain.api.fulfillment.service.IClerkVerificationService;
import com.wayn.domain.api.fulfillment.service.IPackageEntitlementService;
import com.wayn.mobile.framework.security.util.MobileSecurityUtils;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 顾客端 - 我的套餐卡包（权益中心）接口。
 */
@RestController
@AllArgsConstructor
@RequestMapping("fulfillment/entitlements")
public class MobileEntitlementController extends BaseController {

    private final IPackageEntitlementService packageEntitlementService;
    private final IClerkVerificationService clerkVerificationService;

    /**
     * 分页查询当前登录顾客的套餐权益券列表。
     *
     * @param status 可选状态过滤（UNUSED / WAITLISTED / RESERVED / VERIFIED / REFUNDING / REFUNDED / EXPIRED）
     * @return 套餐券分页列表
     */
    @GetMapping
    public R<IPage<EntitlementResVO>> list(@RequestParam(required = false) String status) {
        Long userId = MobileSecurityUtils.getUserId();
        Page<EntitlementResVO> page = getPage();
        return R.success(packageEntitlementService.listUserEntitlements(page, userId, status));
    }

    /**
     * 查询单张套餐权益券详情（包含核销码与关联预约信息）。
     *
     * @param entitlementId 权益券ID
     * @return 套餐券详情
     */
    @GetMapping("{entitlementId}")
    public R<EntitlementResVO> detail(@PathVariable Long entitlementId) {
        Long userId = MobileSecurityUtils.getUserId();
        return R.success(packageEntitlementService.getUserEntitlementDetail(userId, entitlementId));
    }

    /**
     * 查询当前登录顾客指定月份（yyyyMM）的到店核销打卡天数（基于 Redis BitMap）。
     */
    @GetMapping("checkin/monthly")
    public R<Long> monthlyCheckinDays(@RequestParam(required = false) String yearMonth) {
        Long userId = MobileSecurityUtils.getUserId();
        return R.success(clerkVerificationService.getUserMonthlyCheckinDays(userId, yearMonth));
    }
}
