package com.wayn.mobile.api.controller.fulfillment;

import com.wayn.domain.api.fulfillment.request.WaitlistJoinReqVO;
import com.wayn.domain.api.fulfillment.response.WaitlistResVO;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.mobile.framework.security.util.MobileSecurityUtils;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 顾客端 - 约满候补排队（Redis ZSet）接口。
 */
@RestController
@AllArgsConstructor
@RequestMapping("fulfillment/waitlist")
public class MobileWaitlistController {

    private final IWaitlistService waitlistService;

    /**
     * 热门时段约满时加入候补排队（按申请毫秒时间戳进入 Redis ZSet）。
     */
    @PostMapping
    public R<WaitlistResVO> join(@Validated @RequestBody WaitlistJoinReqVO reqVO) {
        Long userId = MobileSecurityUtils.getUserId();
        return R.success(waitlistService.joinWaitlist(userId, reqVO));
    }

    /**
     * 主动取消候补排队，恢复套餐券为待预约。
     */
    @PostMapping("{waitlistId}/cancel")
    public R<Boolean> cancel(@PathVariable Long waitlistId) {
        Long userId = MobileSecurityUtils.getUserId();
        waitlistService.cancelWaitlistByUser(userId, waitlistId);
        return R.success(true);
    }

    /**
     * 查看我的候补列表与实时排队位次。
     */
    @GetMapping("mine")
    public R<List<WaitlistResVO>> mine() {
        Long userId = MobileSecurityUtils.getUserId();
        return R.success(waitlistService.listUserWaitlist(userId));
    }
}
