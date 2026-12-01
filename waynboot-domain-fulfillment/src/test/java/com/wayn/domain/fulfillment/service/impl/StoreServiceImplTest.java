package com.wayn.domain.fulfillment.service.impl;

import com.wayn.domain.api.fulfillment.entity.ShopStore;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.api.fulfillment.request.StoreSaveReqVO;
import com.wayn.domain.fulfillment.support.StoreCacheSyncSupport;
import com.wayn.util.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StoreServiceImplTest {

    @Mock
    private ShopStoreMapper shopStoreMapper;
    @Mock
    private StoreCacheSyncSupport storeCacheSyncSupport;
    @InjectMocks
    private StoreServiceImpl storeService;

    @Test
    void createStoreInsertsAndSyncsGeoAndBloom() {
        StoreSaveReqVO reqVO = new StoreSaveReqVO();
        reqVO.setStoreCode("SF-HZ-009");
        reqVO.setName("刻约·西溪印象城店");
        reqVO.setAddress("余杭区五常大道1号");
        reqVO.setLongitude(new BigDecimal("120.056700"));
        reqVO.setLatitude(new BigDecimal("30.265400"));

        when(shopStoreMapper.selectOne(any())).thenReturn(null);
        when(shopStoreMapper.insert(any(ShopStore.class))).thenAnswer(inv -> {
            ShopStore store = inv.getArgument(0);
            store.setId(9L);
            return 1;
        });

        ShopStore created = storeService.createStore(reqVO);

        assertEquals(9L, created.getId());
        assertEquals(1, created.getStatus());
        verify(storeCacheSyncSupport).syncStoreToRedis(created);
    }

    @Test
    void createStoreRejectsOutOfRangeCoordinates() {
        StoreSaveReqVO reqVO = new StoreSaveReqVO();
        reqVO.setStoreCode("SF-BAD");
        reqVO.setName("非法坐标店");
        reqVO.setAddress("未知");
        reqVO.setLongitude(new BigDecimal("200.0"));
        reqVO.setLatitude(new BigDecimal("30.0"));

        assertThrows(BusinessException.class, () -> storeService.createStore(reqVO));
    }

    @Test
    void deleteStoreMarksLogicalDeleteAndRemovesFromRedis() {
        ShopStore existing = new ShopStore();
        existing.setId(5L);
        existing.setStatus(1);
        existing.setDelFlag(false);
        when(shopStoreMapper.selectOne(any())).thenReturn(existing);

        storeService.deleteStore(5L);

        assertEquals(0, existing.getStatus());
        assertEquals(Boolean.TRUE, existing.getDelFlag());
        verify(shopStoreMapper).updateById(existing);
        verify(storeCacheSyncSupport).removeStoreFromRedis(5L);
    }
}
