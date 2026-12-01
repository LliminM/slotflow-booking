package com.wayn.domain.api.fulfillment.enums;

import lombok.Getter;

/**
 * 顾客套餐权益券状态枚举。
 */
@Getter
public enum EntitlementStatusEnum {

    UNUSED("UNUSED", "待预约"),
    WAITLISTED("WAITLISTED", "候补排队中"),
    RESERVED("RESERVED", "已预约待到店"),
    VERIFIED("VERIFIED", "已到店核销"),
    REFUNDING("REFUNDING", "退款处理中"),
    REFUNDED("REFUNDED", "已退款"),
    EXPIRED("EXPIRED", "已过期");

    private final String code;
    private final String desc;

    EntitlementStatusEnum(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static EntitlementStatusEnum fromCode(String code) {
        for (EntitlementStatusEnum value : values()) {
            if (value.code.equals(code)) {
                return value;
            }
        }
        return null;
    }
}
