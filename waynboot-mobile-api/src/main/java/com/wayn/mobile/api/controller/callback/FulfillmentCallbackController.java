package com.wayn.mobile.api.controller.callback;

import com.alibaba.fastjson.JSONObject;
import com.wayn.domain.api.fulfillment.service.IFulfillmentNotifyService;
import com.wayn.domain.api.fulfillment.service.IReservationLifecycleService;
import com.wayn.domain.api.fulfillment.service.IWaitlistService;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 履约异步消息内部回调入口（仅供 waynboot-message-consumer 消费端调用）。
 */
@Slf4j
@RestController
@AllArgsConstructor
@RequestMapping("callback/fulfillment")
public class FulfillmentCallbackController {

    private final IFulfillmentNotifyService notifyService;
    private final IReservationLifecycleService lifecycleService;
    private final IWaitlistService waitlistService;

    @PostMapping("remind")
    public R<Boolean> remind(@RequestBody String payload) {
        boolean sent = notifyService.processNotification(payload);
        return R.success(sent);
    }

    @PostMapping("noshow")
    public R<Boolean> noShow(@RequestBody String payload) {
        JSONObject obj = JSONObject.parseObject(payload);
        Long reservationId = obj == null ? null : obj.getLong("reservationId");
        boolean transitioned = lifecycleService.handleNoShowTimeout(reservationId);
        return R.success(transitioned);
    }

    @PostMapping("waitlist/promote")
    public R<Long> promoteWaitlist(@RequestBody String payload) {
        JSONObject obj = JSONObject.parseObject(payload);
        Long slotId = obj == null ? null : obj.getLong("slotId");
        Long promotedReservationId = waitlistService.promoteNextForSlot(slotId);
        return R.success(promotedReservationId);
    }
}
