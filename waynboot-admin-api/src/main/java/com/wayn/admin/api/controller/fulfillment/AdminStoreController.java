package com.wayn.admin.api.controller.fulfillment;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.common.base.controller.BaseController;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.request.StoreSaveReqVO;
import com.wayn.domain.api.fulfillment.service.IStoreService;
import com.wayn.util.util.R;
import lombok.AllArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

/**
 * 总部后台 - 连锁门店档案管理接口。
 */
@RestController
@AllArgsConstructor
@RequestMapping("shop/fulfillment/store")
public class AdminStoreController extends BaseController {

    private final IStoreService storeService;

    @PreAuthorize("@ss.hasPermi('shop:store:list')")
    @GetMapping("list")
    public R<IPage<ShopStore>> list(ShopStore query) {
        Page<ShopStore> page = getPage();
        return R.success(storeService.listPage(page, query));
    }

    @PreAuthorize("@ss.hasPermi('shop:store:info')")
    @GetMapping("{storeId}")
    public R<ShopStore> detail(@PathVariable Long storeId) {
        return R.success(storeService.getStoreById(storeId));
    }

    @PreAuthorize("@ss.hasPermi('shop:store:add')")
    @PostMapping
    public R<ShopStore> add(@Validated @RequestBody StoreSaveReqVO reqVO) {
        return R.success(storeService.createStore(reqVO));
    }

    @PreAuthorize("@ss.hasPermi('shop:store:update')")
    @PutMapping
    public R<ShopStore> update(@Validated @RequestBody StoreSaveReqVO reqVO) {
        return R.success(storeService.updateStore(reqVO));
    }

    @PreAuthorize("@ss.hasPermi('shop:store:update')")
    @PutMapping("{storeId}/status/{status}")
    public R<Boolean> updateStatus(@PathVariable Long storeId, @PathVariable Integer status) {
        storeService.updateStatus(storeId, status);
        return R.success(true);
    }

    @PreAuthorize("@ss.hasPermi('shop:store:delete')")
    @DeleteMapping("{storeId}")
    public R<Boolean> delete(@PathVariable Long storeId) {
        storeService.deleteStore(storeId);
        return R.success(true);
    }

    @PreAuthorize("@ss.hasPermi('shop:store:update')")
    @PostMapping("warmup")
    public R<Integer> warmUpGeoAndBloom() {
        return R.success(storeService.warmUpStoreGeoAndBloom());
    }
}
