package com.wayn.message.consumer.fulfillment;

import com.rabbitmq.client.Channel;
import com.wayn.data.redis.constant.RedisKeyEnum;
import com.wayn.message.consumer.client.mobile.MobileApi;
import com.wayn.message.consumer.support.AbstractSingleMessageConsumer;
import com.wayn.message.consumer.support.MessageConsumerSupport;
import com.wayn.message.core.constant.MQConstants;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

import static com.wayn.data.redis.constant.RedisKeyEnum.FULFILLMENT_REMIND_CONSUMER_MAP;

/**
 * 履约即时提醒消费者（预约成功、候补转正、取消、爽约通知）。
 */
@Component
public class FulfillmentRemindConsumer extends AbstractSingleMessageConsumer {

    private final MobileApi mobileApi;

    public FulfillmentRemindConsumer(MessageConsumerSupport messageConsumerSupport, MobileApi mobileApi) {
        super(messageConsumerSupport);
        this.mobileApi = mobileApi;
    }

    @RabbitListener(queues = MQConstants.FULFILLMENT_REMIND_QUEUE)
    public void process(Channel channel, Message message) throws IOException {
        consume(channel, message);
    }

    @Override
    protected String consumerName() {
        return "FulfillmentRemindConsumer";
    }

    @Override
    protected RedisKeyEnum redisKeyEnum() {
        return FULFILLMENT_REMIND_CONSUMER_MAP;
    }

    @Override
    protected void handle(String body) throws Exception {
        mobileApi.fulfillmentRemind(body);
    }
}
