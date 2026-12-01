package com.wayn.domain.api.fulfillment.service;

import com.wayn.domain.api.fulfillment.request.WaitlistJoinReqVO;
import com.wayn.domain.api.fulfillment.response.WaitlistResVO;

import java.util.List;

/**
 * 约满候补排队服务接口（基于 Redis ZSet 按时间戳顺序排队 + MQ 名额释放自动顺延转正）。
 */
public interface IWaitlistService {

    WaitlistResVO joinWaitlist(Long userId, WaitlistJoinReqVO reqVO);

    void cancelWaitlistByUser(Long userId, Long waitlistId);

    /**
     * 退款联动取消当前权益对应的候补记录并移出 Redis ZSet。
     */
    boolean cancelWaitlistForRefund(Long entitlementId);

    List<WaitlistResVO> listUserWaitlist(Long userId);

    /**
     * 当某时段释放名额或临时加号时，原子弹出 ZSet 队首候补记录并顺延转正预约。
     *
     * @param slotId 时段容量ID
     * @return 成功转正生成的预约单 ID，若无有效候补或名额已被抢完返回 null
     */
    Long promoteNextForSlot(Long slotId);
}
