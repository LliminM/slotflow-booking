package com.wayn.admin.api.controller.fulfillment;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.admin.framework.security.util.SecurityUtils;
import com.wayn.common.base.controller.BaseController;
import com.wayn.domain.api.fulfillment.entity.ShopVerificationFlow;
import com.wayn.domain.api.fulfillment.request.VerifyCodeReqVO;
import com.wayn.domain.api.fulfillment.response.ClerkTodayBoardResVO;
import com.wayn.domain.api.fulfillment.response.VerifyResultResVO;
import com.wayn.domain.api.fulfillment.service.IClerkVerificationService;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 门店店员 / 店长端 - 一次性扫码核销、当日排桌看板与核销流水接口。
 * 强制依据当前登录店员账号绑定的 {@code sys_user.store_id} 隔离数据，严禁越权查看或跨店核销。
 */
@RestController
@AllArgsConstructor
@RequestMapping("shop/fulfillment/clerk")
public class ClerkVerificationController extends BaseController {

    private final IClerkVerificationService clerkVerificationService;

    /**
     * 店员扫码/输码执行一次性到店核销。
     */
    @PreAuthorize("@ss.hasPermi('shop:fulfillment:verify')")
    @PostMapping("verify")
    public R<VerifyResultResVO> verify(@Validated @RequestBody VerifyCodeReqVO reqVO) {
        Long clerkUserId = SecurityUtils.getUserId();
        Long boundStoreId = SecurityUtils.getLoginUser().getUser().getStoreId();
        return R.success(clerkVerificationService.verifyByCode(clerkUserId, boundStoreId, reqVO));
    }

    /**
     * 查看本店当日（或指定日期）预约排桌与核销看板。
     */
    @PreAuthorize("@ss.hasPermi('shop:fulfillment:board')")
    @GetMapping("board")
    public R<ClerkTodayBoardResVO> board(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        Long effectiveStoreId = resolveIsolatedStoreId(storeId);
        return R.success(clerkVerificationService.getStoreBoard(effectiveStoreId, date));
    }

    /**
     * 分页查看本店核销明细流水。
     */
    @PreAuthorize("@ss.hasPermi('shop:fulfillment:board')")
    @GetMapping("flows")
    public R<IPage<ShopVerificationFlow>> flows(
            @RequestParam(required = false) Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        Long boundStoreId = SecurityUtils.getLoginUser().getUser().getStoreId();
        Long queryStoreId;
        if (boundStoreId != null) {
            if (storeId != null && !Objects.equals(boundStoreId, storeId)) {
                throw new BusinessException(ReturnCodeEnum.ERROR, "无权查看其他门店核销流水");
            }
            queryStoreId = boundStoreId;
        } else {
            queryStoreId = storeId;
        }
        Page<ShopVerificationFlow> page = getPage();
        return R.success(clerkVerificationService.listVerificationFlows(page, queryStoreId, date));
    }

    private Long resolveIsolatedStoreId(Long requestedStoreId) {
        Long boundStoreId = SecurityUtils.getLoginUser().getUser().getStoreId();
        if (boundStoreId != null) {
            if (requestedStoreId != null && !Objects.equals(boundStoreId, requestedStoreId)) {
                throw new BusinessException(ReturnCodeEnum.ERROR, "无权访问其他门店数据");
            }
            return boundStoreId;
        }
        if (requestedStoreId == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "总部管理员查询看板请指定 storeId");
        }
        return requestedStoreId;
    }
}
