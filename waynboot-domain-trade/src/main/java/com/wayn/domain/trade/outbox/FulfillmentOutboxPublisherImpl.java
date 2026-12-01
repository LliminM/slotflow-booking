package com.wayn.domain.trade.outbox;

import com.wayn.domain.api.fulfillment.service.IFulfillmentOutboxPublisher;
import com.wayn.domain.api.outbox.service.LocalMessageTopics;
import lombok.AllArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 履约域本地消息（Outbox）发布器实现。
 * 通过 DIP 复用交易域 {@link LocalMessageService}，使履约事务与本地消息落库处于同一数据库事务内。
 */
@Component
@AllArgsConstructor
public class FulfillmentOutboxPublisherImpl implements IFulfillmentOutboxPublisher {

    private final LocalMessageService localMessageService;

    @Override
    public void saveOutboxMessage(String messageKey, String topic, String bizId,
                                  String exchangeName, String routingKey, String payload,
                                  Integer delayMillis) {
        localMessageService.saveMessage(LocalMessageCreateCommand.builder()
                .messageKey(messageKey)
                .topic(topic)
                .bizType(LocalMessageTopics.BIZ_TYPE_FULFILLMENT)
                .bizId(bizId)
                .exchangeName(exchangeName)
                .routingKey(routingKey)
                .payload(payload)
                .delayMillis(delayMillis)
                .build());
    }
}
