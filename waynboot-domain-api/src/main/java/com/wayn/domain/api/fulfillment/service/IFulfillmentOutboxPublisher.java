package com.wayn.domain.api.fulfillment.service;

/**
 * 履约域本地消息表（Outbox）发布契约（通过 DIP 复用交易域 LocalMessageService，避免模块循环依赖）。
 */
public interface IFulfillmentOutboxPublisher {

    void saveOutboxMessage(String messageKey, String topic, String bizId,
                           String exchangeName, String routingKey, String payload,
                           Integer delayMillis);
}
