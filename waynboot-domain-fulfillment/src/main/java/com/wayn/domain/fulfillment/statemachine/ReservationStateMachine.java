package com.wayn.domain.fulfillment.statemachine;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wayn.domain.api.fulfillment.entity.ShopReservation;
import com.wayn.domain.api.fulfillment.enums.ReservationStatusEnum;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 门店分时预约单状态机。
 * 保证每笔预约仅能从 {@code RESERVED} 原子流转至 {@code CANCELED}、{@code VERIFIED} 或 {@code NO_SHOW} 三大终态之一，
 * 防止取消、核销与爽约超时并发相互覆盖。
 */
@Component
public class ReservationStateMachine {

    private final Map<ReservationStatusEnum, Set<ReservationStatusEnum>> transitions =
            new EnumMap<>(ReservationStatusEnum.class);

    public ReservationStateMachine() {
        transitions.put(ReservationStatusEnum.RESERVED, EnumSet.of(
                ReservationStatusEnum.CANCELED,
                ReservationStatusEnum.VERIFIED,
                ReservationStatusEnum.NO_SHOW));
        // CANCELED / VERIFIED / NO_SHOW 均为终态
    }

    public boolean canTransition(ReservationStatusEnum currentStatus, ReservationStatusEnum targetStatus) {
        if (currentStatus == null || targetStatus == null) {
            return false;
        }
        Set<ReservationStatusEnum> allowed = transitions.get(currentStatus);
        return allowed != null && allowed.contains(targetStatus);
    }

    public boolean canTransition(String currentCode, ReservationStatusEnum targetStatus) {
        return canTransition(ReservationStatusEnum.fromCode(currentCode), targetStatus);
    }

    public void validateTransition(String currentCode, ReservationStatusEnum targetStatus, String errorMsg) {
        if (!canTransition(currentCode, targetStatus)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, errorMsg);
        }
    }

    /**
     * 向更新条件追加当前期望状态（CAS 条件更新）。
     */
    public void applyExpectedStatus(LambdaUpdateWrapper<ShopReservation> wrapper,
                                    ReservationStatusEnum expectedStatus) {
        wrapper.eq(ShopReservation::getStatus, expectedStatus.getCode());
    }
}
