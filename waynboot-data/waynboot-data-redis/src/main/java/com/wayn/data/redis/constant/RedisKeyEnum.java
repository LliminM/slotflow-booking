package com.wayn.data.redis.constant;

import lombok.Getter;

/**
 * @author: waynaqua
 * @date: 2023/8/10 22:28
 */
@Getter
public enum RedisKeyEnum {

    CAPTCHA_KEY_CACHE(CacheConstants.CACHE_PREFIX + "captcha_key:", 300),
    EMAIL_KEY_CACHE(CacheConstants.CACHE_PREFIX + "email_key:", 300),
    MOBILE_CODE_CACHE(CacheConstants.CACHE_PREFIX + "mobile_code:", 300),
    MOBILE_CODE_SEND_CACHE(CacheConstants.CACHE_PREFIX + "mobile_send_code:", 60),
    ES_SYNC_CACHE(CacheConstants.CACHE_PREFIX + "es_sync_cache", 3600),
    CART_LOCK(CacheConstants.CACHE_PREFIX + "cart_lock:", 3600),
    EMAIL_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "email_consumer_map", 60),
    ORDER_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "order_consumer_key", 60),
    UNPAID_ORDER_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "unpaid_order_consumer_key", 60),
    SECKILL_ORDER_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "seckill_order_consumer_key", 60),
    SECKILL_UNPAID_ORDER_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "seckill_unpaid_order_consumer_key", 60),
    ORDER_RESULT_KEY(CacheConstants.CACHE_PREFIX + "order_result_key:", 60),
    ORDER_UNPAID_KEY(CacheConstants.CACHE_PREFIX + "order_unpaid_key:", 60),
    ORDER_SUBMIT_LOCK(CacheConstants.CACHE_PREFIX + "order_submit_lock:", 60),
    ORDER_SUBMIT_DEDUP_KEY(CacheConstants.CACHE_PREFIX + "order_submit_dedup:", 60),
    GOODS_DETAIL_CACHE(CacheConstants.CACHE_PREFIX + "goods_detail:", 300),
    GOODS_DETAIL_LOCK(CacheConstants.CACHE_PREFIX + "goods_detail_lock:", 10),
    COUPON_RECEIVE_LOCK(CacheConstants.CACHE_PREFIX + "coupon_receive_lock:", 60),
    // === SlotFlow 到店套餐预约与核销履约域 Key ===
    STORE_GEO_KEY(CacheConstants.CACHE_PREFIX + "fulfillment:store:geo", 0),
    STORE_BLOOM_FILTER(CacheConstants.CACHE_PREFIX + "fulfillment:bloom:store", 0),
    STORE_STATIC_CACHE(CacheConstants.CACHE_PREFIX + "fulfillment:store:static:", 1800),
    STORE_STATIC_LOCK(CacheConstants.CACHE_PREFIX + "fulfillment:store:static_lock:", 10),
    STORE_SLOTS_STATIC_CACHE(CacheConstants.CACHE_PREFIX + "fulfillment:slot:static:", 600),
    STORE_SLOTS_STATIC_LOCK(CacheConstants.CACHE_PREFIX + "fulfillment:slot:static_lock:", 10),
    SLOT_REMAIN_COUNTER(CacheConstants.CACHE_PREFIX + "fulfillment:slot:remain:", 86400),
    SLOT_RESERVE_BUCKET(CacheConstants.CACHE_PREFIX + "fulfillment:slot:rate:slot:", 60),
    USER_RESERVE_BUCKET(CacheConstants.CACHE_PREFIX + "fulfillment:slot:rate:user:", 60),
    ENTITLEMENT_HOLD_KEY(CacheConstants.CACHE_PREFIX + "fulfillment:entitlement:hold:", 120),
    ENTITLEMENT_LOCK(CacheConstants.CACHE_PREFIX + "fulfillment:entitlement:lock:", 30),
    SLOT_WAITLIST_ZSET(CacheConstants.CACHE_PREFIX + "fulfillment:slot:waitlist:", 0),
    STORE_DAILY_UV_HLL(CacheConstants.CACHE_PREFIX + "fulfillment:uv:store:", 604800),
    USER_MONTHLY_CHECKIN_BITMAP(CacheConstants.CACHE_PREFIX + "fulfillment:checkin:user:", 7776000),
    FULFILLMENT_REMIND_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "fulfillment:consumer:remind", 86400),
    FULFILLMENT_NOSHOW_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "fulfillment:consumer:noshow", 86400),
    FULFILLMENT_WAITLIST_CONSUMER_MAP(CacheConstants.CACHE_PREFIX + "fulfillment:consumer:waitlist", 86400),
    ;

    private String key;
    private Integer expireSecond;

    RedisKeyEnum(String key, Integer expireSecond) {
        this.key = key;
        this.expireSecond = expireSecond;
    }

    public String getKey(Object param) {
        return this.getKey() + param;
    }

}
