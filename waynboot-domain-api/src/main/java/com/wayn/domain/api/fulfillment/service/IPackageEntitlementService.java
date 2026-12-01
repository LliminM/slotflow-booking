package com.wayn.domain.api.fulfillment.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.response.EntitlementResVO;

/**
 * 顾客套餐卡包（权益中心）查询与过期巡检服务接口。
 */
public interface IPackageEntitlementService {

    IPage<EntitlementResVO> listUserEntitlements(Page<EntitlementResVO> page, Long userId, String status);

    EntitlementResVO getUserEntitlementDetail(Long userId, Long entitlementId);

    /**
     * 批量扫描已超期且仍处于待预约（UNUSED）状态的套餐权益并流转为 EXPIRED。
     *
     * @param limit 单批最大处理数量
     * @return 本次过期数量
     */
    int expireOverdueEntitlements(int limit);
}
