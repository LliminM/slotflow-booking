package com.wayn.domain.api.outbox.service;

/**
 * 本地消息主题常量。
 * 统一定义业务写入和 relay/handler 识别使用的主题，避免硬编码分散在订单链路中。
 */
public final class LocalMessageTopics {

    public static final String BIZ_TYPE_ORDER = "ORDER";

    public static final String BIZ_TYPE_FULFILLMENT = "FULFILLMENT";

    public static final String ORDER_SUBMIT = "ORDER_SUBMIT";

    public static final String ORDER_UNPAID_DELAY = "ORDER_UNPAID_DELAY";

    public static final String ORDER_PAID_POST_ACTION = "ORDER_PAID_POST_ACTION";

    public static final String SECKILL_ORDER_SUBMIT = "SECKILL_ORDER_SUBMIT";

    public static final String ENTITLEMENT_ISSUE = "ENTITLEMENT_ISSUE";

    public static final String RESERVATION_REMIND = "RESERVATION_REMIND";

    public static final String RESERVATION_PRE_REMIND_DELAY = "RESERVATION_PRE_REMIND_DELAY";

    public static final String RESERVATION_NO_SHOW_DELAY = "RESERVATION_NO_SHOW_DELAY";

    public static final String RESERVATION_WAITLIST_PROMOTE = "RESERVATION_WAITLIST_PROMOTE";

    /**
     * 工具类禁止实例化。
     */
    private LocalMessageTopics() {
    }
}
