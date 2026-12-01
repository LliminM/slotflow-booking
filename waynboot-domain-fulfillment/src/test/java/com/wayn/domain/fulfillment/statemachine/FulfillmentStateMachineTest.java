package com.wayn.domain.fulfillment.statemachine;

import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.util.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 履约域双状态机单元测试：重点验证防资损互斥约束（已核销不可退款、退款中不可核销、终态不可逆）。
 */
class FulfillmentStateMachineTest {

    private final EntitlementStateMachine entitlementStateMachine = new EntitlementStateMachine();
    private final ReservationStateMachine reservationStateMachine = new ReservationStateMachine();

    @Test
    void entitlementStateMachineBlocksIllegalFundLossTransitions() {
        assertTrue(entitlementStateMachine.canTransition(EntitlementStatusEnum.UNUSED, EntitlementStatusEnum.RESERVED));
        assertTrue(entitlementStateMachine.canTransition(EntitlementStatusEnum.UNUSED, EntitlementStatusEnum.WAITLISTED));
        assertTrue(entitlementStateMachine.canTransition(EntitlementStatusEnum.WAITLISTED, EntitlementStatusEnum.RESERVED));
        assertTrue(entitlementStateMachine.canTransition(EntitlementStatusEnum.RESERVED, EntitlementStatusEnum.VERIFIED));
        assertTrue(entitlementStateMachine.canTransition(EntitlementStatusEnum.RESERVED, EntitlementStatusEnum.REFUNDING));
        assertTrue(entitlementStateMachine.canTransition(EntitlementStatusEnum.REFUNDING, EntitlementStatusEnum.REFUNDED));

        // 核销后绝不允许再进入退款
        assertFalse(entitlementStateMachine.canTransition(EntitlementStatusEnum.VERIFIED, EntitlementStatusEnum.REFUNDING));
        assertFalse(entitlementStateMachine.canTransition(EntitlementStatusEnum.VERIFIED, EntitlementStatusEnum.REFUNDED));
        // 退款中或已退款绝不允许再被店员核销或重新预约
        assertFalse(entitlementStateMachine.canTransition(EntitlementStatusEnum.REFUNDING, EntitlementStatusEnum.VERIFIED));
        assertFalse(entitlementStateMachine.canTransition(EntitlementStatusEnum.REFUNDED, EntitlementStatusEnum.VERIFIED));
        assertFalse(entitlementStateMachine.canTransition(EntitlementStatusEnum.REFUNDED, EntitlementStatusEnum.RESERVED));

        assertThrows(BusinessException.class, () -> entitlementStateMachine.validateTransition(
                EntitlementStatusEnum.VERIFIED.getCode(), EntitlementStatusEnum.REFUNDING, "已核销套餐不可退款"));
    }

    @Test
    void reservationStateMachineEnforcesTerminalStates() {
        assertTrue(reservationStateMachine.canTransition(ReservationStatusEnum.RESERVED, ReservationStatusEnum.VERIFIED));
        assertTrue(reservationStateMachine.canTransition(ReservationStatusEnum.RESERVED, ReservationStatusEnum.CANCELED));
        assertTrue(reservationStateMachine.canTransition(ReservationStatusEnum.RESERVED, ReservationStatusEnum.NO_SHOW));

        assertFalse(reservationStateMachine.canTransition(ReservationStatusEnum.CANCELED, ReservationStatusEnum.VERIFIED));
        assertFalse(reservationStateMachine.canTransition(ReservationStatusEnum.VERIFIED, ReservationStatusEnum.CANCELED));
        assertFalse(reservationStateMachine.canTransition(ReservationStatusEnum.NO_SHOW, ReservationStatusEnum.VERIFIED));
    }
}
