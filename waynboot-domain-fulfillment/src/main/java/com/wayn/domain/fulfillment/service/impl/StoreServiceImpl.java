package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.request.StoreSaveReqVO;
import com.wayn.domain.api.fulfillment.service.IStoreService;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/**
 * 连锁门店档案管理服务实现。
 * 门店变更时同步维护 Redis GEO、布隆过滤器与静态详情缓存。
 */
@Slf4j
@Service
@AllArgsConstructor
public class StoreServiceImpl implements IStoreService {

    private static final BigDecimal MIN_LNG = new BigDecimal("-180");
    private static final BigDecimal MAX_LNG = new BigDecimal("180");
    private static final BigDecimal MIN_LAT = new BigDecimal("-90");
    private static final BigDecimal MAX_LAT = new BigDecimal("90");

    private final ShopStoreMapper shopStoreMapper;
    private final StoreCacheSyncSupport storeCacheSyncSupport;

    @Override
    public IPage<ShopStore> listPage(Page<ShopStore> page, ShopStore query) {
        LambdaQueryWrapper<ShopStore> wrapper = Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getDelFlag, false)
                .like(query != null && StringUtils.isNotBlank(query.getName()), ShopStore::getName,
                        query == null ? null : query.getName())
                .eq(query != null && StringUtils.isNotBlank(query.getCity()), ShopStore::getCity,
                        query == null ? null : query.getCity())
                .eq(query != null && query.getStatus() != null, ShopStore::getStatus,
                        query == null ? null : query.getStatus())
                .orderByDesc(ShopStore::getCreateTime);
        return shopStoreMapper.selectPage(page, wrapper);
    }

    @Override
    public ShopStore getStoreById(Long storeId) {
        ShopStore store = shopStoreMapper.selectOne(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getId, storeId)
                .eq(ShopStore::getDelFlag, false));
        if (store == null) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "门店不存在");
        }
        return store;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ShopStore createStore(StoreSaveReqVO reqVO) {
        validateCoordinates(reqVO.getLongitude(), reqVO.getLatitude());
        ensureStoreCodeUnique(reqVO.getStoreCode(), null);

        ShopStore store = new ShopStore();
        copyProperties(reqVO, store);
        store.setStatus(reqVO.getStatus() == null ? 1 : reqVO.getStatus());
        store.setDelFlag(false);
        Date now = new Date();
        store.setCreateTime(now);
        store.setUpdateTime(now);
        shopStoreMapper.insert(store);

        storeCacheSyncSupport.syncStoreToRedis(store);
        return store;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ShopStore updateStore(StoreSaveReqVO reqVO) {
        if (reqVO.getId() == null) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_MISS_ERROR, "门店ID不能为空");
        }
        validateCoordinates(reqVO.getLongitude(), reqVO.getLatitude());
        ShopStore existing = getStoreById(reqVO.getId());
        ensureStoreCodeUnique(reqVO.getStoreCode(), existing.getId());

        copyProperties(reqVO, existing);
        if (reqVO.getStatus() != null) {
            existing.setStatus(reqVO.getStatus());
        }
        existing.setUpdateTime(new Date());
        shopStoreMapper.updateById(existing);

        storeCacheSyncSupport.syncStoreToRedis(existing);
        return existing;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(Long storeId, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR, "门店状态仅支持 0 或 1");
        }
        ShopStore existing = getStoreById(storeId);
        existing.setStatus(status);
        existing.setUpdateTime(new Date());
        shopStoreMapper.updateById(existing);

        storeCacheSyncSupport.syncStoreToRedis(existing);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteStore(Long storeId) {
        ShopStore existing = getStoreById(storeId);
        existing.setDelFlag(true);
        existing.setStatus(0);
        existing.setUpdateTime(new Date());
        shopStoreMapper.updateById(existing);

        storeCacheSyncSupport.removeStoreFromRedis(storeId);
    }

    @Override
    public int warmUpStoreGeoAndBloom() {
        storeCacheSyncSupport.initStoreBloomFilter();
        List<ShopStore> activeStores = shopStoreMapper.selectList(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getDelFlag, false)
                .eq(ShopStore::getStatus, 1));
        for (ShopStore store : activeStores) {
            storeCacheSyncSupport.syncStoreToRedis(store);
        }
        log.info("门店 Redis GEO 与布隆过滤器预热完成, activeStoreCount={}", activeStores.size());
        return activeStores.size();
    }

    private void ensureStoreCodeUnique(String storeCode, Long excludeId) {
        ShopStore duplicate = shopStoreMapper.selectOne(Wrappers.lambdaQuery(ShopStore.class)
                .eq(ShopStore::getStoreCode, storeCode)
                .last("limit 1"));
        if (duplicate != null && !Objects.equals(duplicate.getId(), excludeId)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, "门店编码已存在: " + storeCode);
        }
    }

    private void validateCoordinates(BigDecimal longitude, BigDecimal latitude) {
        if (longitude == null || latitude == null
                || longitude.compareTo(MIN_LNG) < 0 || longitude.compareTo(MAX_LNG) > 0
                || latitude.compareTo(MIN_LAT) < 0 || latitude.compareTo(MAX_LAT) > 0) {
            throw new BusinessException(ReturnCodeEnum.PARAMETER_ERROR, "门店经纬度坐标不合法");
        }
    }

    private void copyProperties(StoreSaveReqVO reqVO, ShopStore target) {
        target.setStoreCode(reqVO.getStoreCode().trim());
        target.setName(reqVO.getName().trim());
        target.setCity(StringUtils.defaultString(reqVO.getCity()));
        target.setAddress(reqVO.getAddress().trim());
        target.setPhone(StringUtils.defaultString(reqVO.getPhone()));
        target.setLongitude(reqVO.getLongitude());
        target.setLatitude(reqVO.getLatitude());
        target.setBusinessHours(StringUtils.defaultIfBlank(reqVO.getBusinessHours(), "11:00-22:00"));
    }
}
