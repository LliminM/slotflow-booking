package com.wayn.admin.api.controller.fulfillment;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.admin.framework.security.util.SecurityUtils;
import com.wayn.common.base.controller.BaseController;
import com.wayn.domain.api.fulfillment.entity.ShopSlotReconcileLog;
import com.wayn.domain.api.fulfillment.response.SlotReconcileSummaryResVO;
import com.wayn.domain.api.fulfillment.service.ISlotReconciliationService;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.domain.api.outbox.entity.LocalMessage;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import com.wayn.domain.trade.outbox.LocalMessageCompensationService;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 总部后台 - 履约巡检对账与异常消息人工补偿兜底接口。
 */
@RestController
@AllArgsConstructor
@RequestMapping("shop/fulfillment/ops")
public class AdminFulfillmentOpsController extends BaseController {

    private final ISlotReconciliationService slotReconciliationService;
    private final LocalMessageCompensationService localMessageCompensationService;
    private final IWaitlistService waitlistService;

    /**
     * 分页查看门店名额与 Redis 缓存对账异常日志。
     */
    @PreAuthorize("@ss.hasPermi('ops:fulfillment:reconcile')")
    @GetMapping("reconcile/logs")
    public R<IPage<ShopSlotReconcileLog>> reconcileLogs(
            @RequestParam(required = false) String diffType,
            @RequestParam(required = false) Boolean repaired) {
        Page<ShopSlotReconcileLog> page = getPage();
        return R.success(slotReconciliationService.listReconcileLogs(page, diffType, repaired));
    }

    /**
     * 手动触发 DB 内部名额对账（可选择是否自动修复 booked_count）。
     */
    @PreAuthorize("@ss.hasPermi('ops:fulfillment:reconcile')")
    @PostMapping("reconcile/db")
    public R<SlotReconcileSummaryResVO> reconcileDb(
            @RequestParam(defaultValue = "7") Integer daysAhead,
            @RequestParam(defaultValue = "true") Boolean repair) {
        return R.success(slotReconciliationService.reconcileDbBookedCounts(daysAhead, Boolean.TRUE.equals(repair)));
    }

    /**
     * 手动触发 Redis 时段剩余名额快照漂移校准。
     */
    @PreAuthorize("@ss.hasPermi('ops:fulfillment:reconcile')")
    @PostMapping("reconcile/redis")
    public R<SlotReconcileSummaryResVO> calibrateRedis(
            @RequestParam(defaultValue = "7") Integer daysAhead,
            @RequestParam(defaultValue = "true") Boolean repair) {
        return R.success(slotReconciliationService.calibrateRedisSlotRemains(daysAhead, Boolean.TRUE.equals(repair)));
    }

    /**
     * 查询履约域失败的本地消息列表（发券、提醒、候补转正、爽约延迟）。
     */
    @PreAuthorize("@ss.hasPermi('ops:fulfillment:message')")
    @GetMapping("messages/failed")
    public R<List<LocalMessage>> failedMessages(
            @RequestParam(defaultValue = "50") Integer limit,
            @RequestParam(defaultValue = "true") Boolean onlyFulfillment) {
        List<LocalMessage> failed = localMessageCompensationService.listFailedMessages(limit);
        if (Boolean.TRUE.equals(onlyFulfillment)) {
            failed = failed.stream()
                    .filter(m -> LocalMessageTopics.BIZ_TYPE_FULFILLMENT.equals(m.getBizType())
                            || LocalMessageTopics.ORDER_PAID_POST_ACTION.equals(m.getTopic()))
                    .toList();
        }
        return R.success(failed);
    }

    /**
     * 一键人工重投指定的履约失败本地消息。
     */
    @PreAuthorize("@ss.hasPermi('ops:fulfillment:message')")
    @PostMapping("messages/{messageId}/retry")
    public R<Boolean> retryFailedMessage(@PathVariable Long messageId) {
        String operator = SecurityUtils.getUsername();
        return R.success(localMessageCompensationService.retryFailedMessage(messageId, operator));
    }

    /**
     * 人工兜底触发指定时段的候补队列顺延转正。
     */
    @PreAuthorize("@ss.hasPermi('ops:fulfillment:reconcile')")
    @PostMapping("waitlist/{slotId}/promote")
    public R<Long> triggerWaitlistPromote(@PathVariable Long slotId) {
        return R.success(waitlistService.promoteNextForSlot(slotId));
    }
}
