package com.wayn.domain.fulfillment.service.impl;

import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.domain.api.fulfillment.mapper.ShopPackageEntitlementMapper;
import com.wayn.domain.api.fulfillment.mapper.ShopReservationMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FulfillmentNotifyServiceImplTest {

    @Mock
    private ShopReservationMapper reservationMapper;
    @Mock
    private ShopPackageEntitlementMapper entitlementMapper;
    @InjectMocks
    private FulfillmentNotifyServiceImpl service;

    @Test
    void discardsStalePreRemindWhenReservationAlreadyCanceled() {
        ShopReservation canceled = new ShopReservation();
        canceled.setId(88L);
        canceled.setEntitlementId(10L);
        canceled.setStatus(ReservationStatusEnum.CANCELED.getCode());
        when(reservationMapper.selectById(88L)).thenReturn(canceled);

        String payload = "{\"reservationId\":88,\"userId\":7,\"eventType\":\"RESERVATION_PRE_REMIND\"}";

        assertFalse(service.processNotification(payload));
    }

    @Test
    void sendsPreRemindWhenReservationAndEntitlementStillActive() {
        ShopReservation reserved = new ShopReservation();
        reserved.setId(89L);
        reserved.setEntitlementId(11L);
        reserved.setStatus(ReservationStatusEnum.RESERVED.getCode());
        ShopPackageEntitlement ent = new ShopPackageEntitlement();
        ent.setId(11L);
        ent.setStatus(EntitlementStatusEnum.RESERVED.getCode());

        when(reservationMapper.selectById(89L)).thenReturn(reserved);
        when(entitlementMapper.selectById(11L)).thenReturn(ent);

        String payload = "{\"reservationId\":89,\"userId\":7,\"eventType\":\"RESERVATION_PRE_REMIND\"}";

        assertTrue(service.processNotification(payload));
    }
}
