package com.wayn.domain.api.fulfillment.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.request.StoreSaveReqVO;

/**
 * 连锁门店档案管理服务接口。
 */
public interface IStoreService {

    IPage<ShopStore> listPage(Page<ShopStore> page, ShopStore query);

    ShopStore getStoreById(Long storeId);

    ShopStore createStore(StoreSaveReqVO reqVO);

    ShopStore updateStore(StoreSaveReqVO reqVO);

    void updateStatus(Long storeId, Integer status);

    void deleteStore(Long storeId);

    /**
     * 预热全量营业门店到 Redis GEO 和布隆过滤器。
     *
     * @return 预热门店数量
     */
    int warmUpStoreGeoAndBloom();
}
