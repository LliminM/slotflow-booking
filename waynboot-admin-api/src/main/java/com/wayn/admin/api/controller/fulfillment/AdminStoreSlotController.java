package com.wayn.admin.api.controller.fulfillment;

import com.wayn.domain.api.fulfillment.entity.ShopStoreSlot;
import com.wayn.domain.api.fulfillment.entity.ShopStoreSlotTemplate;
import com.wayn.domain.api.fulfillment.request.SlotAdjustReqVO;
import com.wayn.domain.api.fulfillment.request.SlotReleaseReqVO;
import com.wayn.domain.api.fulfillment.request.SlotTemplateSaveReqVO;
import com.wayn.domain.api.fulfillment.response.SlotReleaseResVO;
import com.wayn.domain.api.fulfillment.service.IStoreSlotAdminService;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * 总部后台 - 门店分时排班模板与容量放号管理接口。
 */
@RestController
@AllArgsConstructor
@RequestMapping("shop/fulfillment/slot")
public class AdminStoreSlotController {

    private final IStoreSlotAdminService storeSlotAdminService;

    @PreAuthorize("@ss.hasPermi('shop:slot:list')")
    @GetMapping("templates/{storeId}")
    public R<List<ShopStoreSlotTemplate>> listTemplates(@PathVariable Long storeId) {
        return R.success(storeSlotAdminService.listTemplates(storeId));
    }

    @PreAuthorize("@ss.hasPermi('shop:slot:add')")
    @PostMapping("templates")
    public R<ShopStoreSlotTemplate> saveTemplate(@Validated @RequestBody SlotTemplateSaveReqVO reqVO) {
        return R.success(storeSlotAdminService.saveTemplate(reqVO));
    }

    @PreAuthorize("@ss.hasPermi('shop:slot:update')")
    @PutMapping("templates")
    public R<ShopStoreSlotTemplate> updateTemplate(@Validated @RequestBody SlotTemplateSaveReqVO reqVO) {
        return R.success(storeSlotAdminService.updateTemplate(reqVO));
    }

    @PreAuthorize("@ss.hasPermi('shop:slot:delete')")
    @DeleteMapping("templates/{templateId}")
    public R<Boolean> deleteTemplate(@PathVariable Long templateId) {
        storeSlotAdminService.deleteTemplate(templateId);
        return R.success(true);
    }

    @PreAuthorize("@ss.hasPermi('shop:slot:add')")
    @PostMapping("release")
    public R<SlotReleaseResVO> releaseSlots(@Validated @RequestBody SlotReleaseReqVO reqVO) {
        return R.success(storeSlotAdminService.releaseSlots(reqVO));
    }

    @PreAuthorize("@ss.hasPermi('shop:slot:update')")
    @PutMapping("{slotId}/adjust")
    public R<ShopStoreSlot> adjustSlot(@PathVariable Long slotId, @Validated @RequestBody SlotAdjustReqVO reqVO) {
        return R.success(storeSlotAdminService.adjustSlot(slotId, reqVO));
    }

    @PreAuthorize("@ss.hasPermi('shop:slot:list')")
    @GetMapping("list/{storeId}")
    public R<List<ShopStoreSlot>> listStoreSlots(
            @PathVariable Long storeId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return R.success(storeSlotAdminService.listStoreSlots(storeId, startDate, endDate));
    }
}
