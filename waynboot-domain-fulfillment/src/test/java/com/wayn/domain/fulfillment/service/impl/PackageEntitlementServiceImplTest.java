package com.wayn.domain.fulfillment.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopStoreMapper;
import com.wayn.domain.fulfillment.statemachine.EntitlementStateMachine;
import com.wayn.util.exception.BusinessException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PackageEntitlementServiceImplTest {

    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private ShopStoreMapper storeMapper;

    @BeforeAll
    static void initTableInfo() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ShopPackageEntitlement.class);
    }

    @Test
    void getUserEntitlementDetailBlocksUnauthorizedUser() {
        PackageEntitlementServiceImpl service = new PackageEntitlementServiceImpl(
                entitlementMapper, reservationMapper, storeMapper, new EntitlementStateMachine());
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(1L);
        ent.setUserId(99L);
        when(entitlementMapper.selectById(1L)).thenReturn(ent);

        assertThrows(BusinessException.class, () -> service.getUserEntitlementDetail(100L, 1L));
    }

    @Test
    void expireOverdueEntitlementsUpdatesViaCas() {
        PackageEntitlementServiceImpl service = new PackageEntitlementServiceImpl(
                entitlementMapper, reservationMapper, storeMapper, new EntitlementStateMachine());
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(11L);
        ent.setStatus(EntitlementStatusEnum.UNUSED.getCode());
        when(entitlementMapper.selectList(any())).thenReturn(List.of(ent));
        when(entitlementMapper.update(isNull(), any())).thenReturn(1);

        int expired = service.expireOverdueEntitlements(100);

        assertEquals(1, expired);
    }
}
