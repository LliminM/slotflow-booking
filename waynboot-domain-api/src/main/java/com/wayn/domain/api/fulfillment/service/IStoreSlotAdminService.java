package com.wayn.domain.api.fulfillment.service;

import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlotTemplate;
import com.wayn.domain.api.fulfillment.request.SlotAdjustReqVO;
import com.wayn.domain.api.fulfillment.request.SlotReleaseReqVO;
import com.wayn.domain.api.fulfillment.request.SlotTemplateSaveReqVO;
import com.wayn.domain.api.fulfillment.response.SlotReleaseResVO;

import java.time.LocalDate;
import java.util.List;

/**
 * 门店分时排班模板与容量放号管理服务接口。
 */
public interface IStoreSlotAdminService {

    List<ShopStoreSlotTemplate> listTemplates(Long storeId);

    ShopStoreSlotTemplate saveTemplate(SlotTemplateSaveReqVO reqVO);

    ShopStoreSlotTemplate updateTemplate(SlotTemplateSaveReqVO reqVO);

    void deleteTemplate(Long templateId);

    /**
     * 按日期范围一键放号（幂等生成时段容量并预热 Redis 余量快照）。
     */
    SlotReleaseResVO releaseSlots(SlotReleaseReqVO reqVO);

    /**
     * 为所有营业中门店自动生成未来 N 天时段容量池（用于定时放号任务）。
     */
    int releaseFutureSlotsForAllStores(int daysAhead);

    /**
     * 单个时段临时调容或临时关停/重开。
     */
    ShopStoreSlot adjustSlot(Long slotId, SlotAdjustReqVO reqVO);

    /**
     * 查询门店指定日期范围内的分时容量池。
     */
    List<ShopStoreSlot> listStoreSlots(Long storeId, LocalDate startDate, LocalDate endDate);
}
