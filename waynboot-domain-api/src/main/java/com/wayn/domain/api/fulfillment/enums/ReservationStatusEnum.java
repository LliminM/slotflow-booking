package com.wayn.domain.api.fulfillment.enums;

import lombok.Getter;

/**
 * 门店分时预约单状态枚举。
 */
@Getter
public enum ReservationStatusEnum {

    RESERVED("RESERVED", "已预约"),
    CANCELED("CANCELED", "已取消"),
    VERIFIED("VERIFIED", "已核销"),
    NO_SHOW("NO_SHOW", "已爽约");

    private final String code;
    private final String desc;

    ReservationStatusEnum(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static ReservationStatusEnum fromCode(String code) {
        for (ReservationStatusEnum value : values()) {
            if (value.code.equals(code)) {
                return value;
            }
        }
        return null;
    }
}
