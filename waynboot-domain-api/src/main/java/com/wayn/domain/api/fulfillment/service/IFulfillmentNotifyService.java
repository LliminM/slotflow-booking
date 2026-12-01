package com.wayn.domain.api.fulfillment.service;

/**
 * 履约异步消息通知服务接口（发送前强制回查预约与权益最新状态，杜绝脏提醒）。
 */
public interface IFulfillmentNotifyService {

    /**
     * 处理异步履约提醒事件（预约成功、候补转正、取消、爽约、临近到店提醒）。
     *
     * @param payloadJson 消息 JSON
     * @return true=校验有效并已发送；false=预约/权益状态已变化，按防脏提醒策略丢弃
     */
    boolean processNotification(String payloadJson);
}
