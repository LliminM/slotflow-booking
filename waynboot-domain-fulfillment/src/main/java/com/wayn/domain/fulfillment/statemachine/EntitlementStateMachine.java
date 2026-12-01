package com.wayn.domain.fulfillment.statemachine;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wayn.domain.api.fulfillment.entity.ShopPackageEntitlement;
import com.wayn.domain.api.fulfillment.enums.EntitlementStatusEnum;
import com.wayn.util.enums.ReturnCodeEnum;
import com.wayn.util.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 套餐权益券状态机。
 * 严格约束「待预约 / 候补中 / 已预约 / 退款中 / 已核销 / 已退款 / 已过期」的合法流转，
 * 所有数据库状态变更必须附带当前期望状态条件（CAS），彻底杜绝退款、取消与核销并发冲突引发资损。
 */
@Component
public class EntitlementStateMachine {

    private final Map<EntitlementStatusEnum, Set<EntitlementStatusEnum>> transitions =
            new EnumMap<>(EntitlementStatusEnum.class);

    public EntitlementStateMachine() {
        transitions.put(EntitlementStatusEnum.UNUSED, EnumSet.of(
                EntitlementStatusEnum.WAITLISTED,
                EntitlementStatusEnum.RESERVED,
                EntitlementStatusEnum.REFUNDING,
                EntitlementStatusEnum.EXPIRED));
        transitions.put(EntitlementStatusEnum.WAITLISTED, EnumSet.of(
                EntitlementStatusEnum.UNUSED,
                EntitlementStatusEnum.RESERVED,
                EntitlementStatusEnum.REFUNDING,
                EntitlementStatusEnum.EXPIRED));
        transitions.put(EntitlementStatusEnum.RESERVED, EnumSet.of(
                EntitlementStatusEnum.UNUSED,
                EntitlementStatusEnum.VERIFIED,
                EntitlementStatusEnum.REFUNDING,
                EntitlementStatusEnum.EXPIRED));
        transitions.put(EntitlementStatusEnum.REFUNDING, EnumSet.of(
                EntitlementStatusEnum.REFUNDED,
                EntitlementStatusEnum.UNUSED));
        // VERIFIED / REFUNDED / EXPIRED 均为终态，不允许再流转
    }

    public boolean canTransition(EntitlementStatusEnum currentStatus, EntitlementStatusEnum targetStatus) {
        if (currentStatus == null || targetStatus == null) {
            return false;
        }
        Set<EntitlementStatusEnum> allowed = transitions.get(currentStatus);
        return allowed != null && allowed.contains(targetStatus);
    }

    public boolean canTransition(String currentCode, EntitlementStatusEnum targetStatus) {
        return canTransition(EntitlementStatusEnum.fromCode(currentCode), targetStatus);
    }

    public void validateTransition(String currentCode, EntitlementStatusEnum targetStatus, String errorMsg) {
        if (!canTransition(currentCode, targetStatus)) {
            throw new BusinessException(ReturnCodeEnum.ERROR, errorMsg);
        }
    }

    /**
     * 向更新条件追加当前期望状态（CAS 条件更新）。
     */
    public void applyExpectedStatus(LambdaUpdateWrapper<ShopPackageEntitlement> wrapper,
                                    EntitlementStatusEnum expectedStatus) {
        wrapper.eq(ShopPackageEntitlement::getStatus, expectedStatus.getCode());
    }
}
