package com.wayn.domain.api.fulfillment.enums;

import lombok.Getter;

/**
 * 预约来源类型枚举。
 */
@Getter
public enum ReservationSourceEnum {

    DIRECT("DIRECT", "主动预约"),
    WAITLIST_PROMOTE("WAITLIST_PROMOTE", "候补转正");

    private final String code;
    private final String desc;

    ReservationSourceEnum(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
