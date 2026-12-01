package com.wayn.domain.api.fulfillment.enums;

import lombok.Getter;

/**
 * 约满候补单状态枚举。
 */
@Getter
public enum WaitlistStatusEnum {

    WAITING("WAITING", "排队中"),
    PROMOTED("PROMOTED", "已转正预约"),
    CANCELED("CANCELED", "已取消"),
    EXPIRED("EXPIRED", "已过期失效");

    private final String code;
    private final String desc;

    WaitlistStatusEnum(String code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
