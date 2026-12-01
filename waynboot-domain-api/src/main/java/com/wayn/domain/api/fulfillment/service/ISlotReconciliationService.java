package com.wayn.domain.api.fulfillment.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.entity.ShopSlotReconcileLog;
import com.wayn.domain.api.fulfillment.response.SlotReconcileSummaryResVO;

/**
 * 门店分时名额对账与 Redis 余量快照漂移校准服务接口。
 */
public interface ISlotReconciliationService {

    /**
     * DB 内部名额对账：比对 shop_store_slot.booked_count 与 shop_reservation 有效占用数，差异落盘并受控修复。
     */
    SlotReconcileSummaryResVO reconcileDbBookedCounts(int daysAhead, boolean autoRepair);

    /**
     * Redis vs MySQL 缓存漂移校准：通过 Pipeline 批量比对 Redis 剩余名额快照，缺失或漂移时记录日志并自动回刷。
     */
    SlotReconcileSummaryResVO calibrateRedisSlotRemains(int daysAhead, boolean autoRepair);

    /**
     * 分页查询对账异常日志。
     */
    IPage<ShopSlotReconcileLog> listReconcileLogs(Page<ShopSlotReconcileLog> page, String diffType, Boolean repaired);
}
