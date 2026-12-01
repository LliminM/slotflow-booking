package com.wayn.message.core.constant;

public class MQConstants {

    public static final int RESULT_SUCCESS_CODE = 200;

    public static final String EMAIL_DIRECT_QUEUE = "email_direct_queue";
    public static final String EMAIL_DIRECT_EXCHANGE = "email_direct_exchange";
    public static final String EMAIL_DIRECT_ROUTING = "email_direct_routing";

    public static final String ORDER_DIRECT_QUEUE = "order_direct_queue";
    public static final String ORDER_DIRECT_EXCHANGE = "order_direct_exchange";
    public static final String ORDER_DIRECT_ROUTING = "order_direct_routing";

    public static final String ORDER_DELAY_QUEUE = "order_delay_queue";
    public static final String ORDER_DELAY_EXCHANGE = "order_delay_exchange";
    public static final String ORDER_DELAY_ROUTING = "order_delay_routing";

    public static final String SECKILL_ORDER_DIRECT_QUEUE = "seckill_order_direct_queue";
    public static final String SECKILL_ORDER_DIRECT_EXCHANGE = "seckill_order_direct_exchange";
    public static final String SECKILL_ORDER_DIRECT_ROUTING = "seckill_order_direct_routing";

    public static final String SECKILL_ORDER_DELAY_QUEUE = "seckill_order_delay_queue";
    public static final String SECKILL_ORDER_DELAY_ROUTING = "seckill_order_delay_routing";

    public static final String DL_TOPIC_EXCHANGE = "dl-topic-exchange";
    public static final String DL_QUEUE = "dl-queue";
    public static final String DL_ROUTING_KEY = "dl-routing-key";

    // === SlotFlow 到店履约异步消息队列 ===
    public static final String FULFILLMENT_DIRECT_EXCHANGE = "fulfillment_direct_exchange";
    public static final String FULFILLMENT_REMIND_QUEUE = "fulfillment_remind_queue";
    public static final String FULFILLMENT_REMIND_ROUTING = "fulfillment_remind_routing";

    public static final String FULFILLMENT_WAITLIST_QUEUE = "fulfillment_waitlist_queue";
    public static final String FULFILLMENT_WAITLIST_ROUTING = "fulfillment_waitlist_routing";

    public static final String FULFILLMENT_NOSHOW_DELAY_QUEUE = "fulfillment_noshow_delay_queue";
    public static final String FULFILLMENT_NOSHOW_DELAY_ROUTING = "fulfillment_noshow_delay_routing";

    public static final String FULFILLMENT_PRE_REMIND_DELAY_QUEUE = "fulfillment_pre_remind_delay_queue";
    public static final String FULFILLMENT_PRE_REMIND_DELAY_ROUTING = "fulfillment_pre_remind_delay_routing";

}
