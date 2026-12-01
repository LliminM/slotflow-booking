package com.wayn.domain.api.fulfillment.service;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.request.NearbyStoreQueryReqVO;
import com.wayn.domain.api.fulfillment.response.NearbyStoreResVO;
import com.wayn.domain.api.fulfillment.response.StoreSlotsDetailResVO;

import java.time.LocalDate;

/**
 * 顾客端门店发现与分时余量查询服务接口。
 */
public interface IStoreBrowseService {

    /**
     * 基于 Redis GEO + Pipeline 搜索附近有空位的门店。
     */
    IPage<NearbyStoreResVO> searchNearbyStores(NearbyStoreQueryReqVO query, Long currentUserId);

    /**
     * 基于动静分离缓存（布隆过滤 + 互斥锁/逻辑过期 + Pipeline 动态余量）查询门店某日可预约时段，
     * 并通过 HyperLogLog 记录门店日访问 UV。
     */
    StoreSlotsDetailResVO getStoreSlots(Long storeId, LocalDate slotDate, String visitorKey);

    /**
     * 查询带防穿透/防击穿保护的门店静态档案。
     */
    ShopStore getStoreDetailCached(Long storeId, String visitorKey);
}
